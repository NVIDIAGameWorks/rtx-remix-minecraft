/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod.dh;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.enums.config.EDhApiLodShading;
import com.seibel.distanthorizons.api.interfaces.config.IDhApiConfig;
import com.seibel.distanthorizons.api.interfaces.config.IDhApiConfigValue;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderProxy;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeDeferredRenderEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeRenderEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiCancelableEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * The Distant Horizons API calls the LOD capture needs. Only ever loaded with
 * Distant Horizons installed, so nothing else in the mod names its types.
 */
public final class DistantHorizonsCompat {

    public record AtlasTile(int id, byte[] rgba) {}
    public record AtlasSnapshot(int width, int height, long generation, List<AtlasTile> tiles) {}

    private static final Logger LOGGER = LoggerFactory.getLogger(DistantHorizonsCompat.class);
    /** Shown in Distant Horizons' menu beside the options this mod overrides. */
    private static final String OWNER = "RTX Remix";
    private static final int RETRY_FRAMES = 300;

    private static volatile boolean suppressed;
    private static boolean wantedCapturing;
    private static boolean shadingCapturing;
    private static boolean eventsBound;
    private static IDhApiConfigValue<Integer> renderDistance;
    private static final DistantHorizonsAtlas ATLAS = new DistantHorizonsAtlas();
    private static volatile OverrideState overrideState = OverrideState.BASE;
    private static int operation;
    private static int frame;
    private static int retryAt;

    private enum OverrideState {
        BASE,
        INSTALLING,
        INSTALLED,
        CLEARING
    }

    private DistantHorizonsCompat() {}

    /**
     * Render thread, on a change to either. {@code suppressed} is whether Remix
     * draws the world: Distant Horizons then draws nothing, since its LODs
     * would be rasterized over the path traced frame, and uploads no buffers
     * to draw them from. {@code capturing} is whether Remix draws the LODs as
     * well: Distant Horizons then stops baking face shading into their
     * colours, since Remix lights them. Either way it rebuilds every section,
     * which is how a capture that starts late receives the sections already
     * built, and how Distant Horizons gets its buffers back.
     */
    public static void set(boolean suppressed, boolean capturing) {
        DistantHorizonsCompat.suppressed = suppressed;
        wantedCapturing = capturing;
        frame++;
        if (!eventsBound) {
            eventsBound = true;
            DhApi.events.bind(DhApiBeforeRenderEvent.class, new CancelRender());
            DhApi.events.bind(DhApiBeforeDeferredRenderEvent.class, new CancelDeferredRender());
        }
        updateShading();
        updateRendererOverride();
    }

    private static void updateShading() {
        IDhApiConfig configs = DhApi.Delayed.configs;
        if (configs == null || wantedCapturing == shadingCapturing) return;
        IDhApiConfigValue<EDhApiLodShading> shading = configs.graphics().lodShading();
        if (wantedCapturing) {
            shading.setValue(EDhApiLodShading.DISABLED, OWNER);
        } else {
            shading.clearValue();
        }
        shadingCapturing = wantedCapturing;
    }

    private static void updateRendererOverride() {
        IDhApiRenderProxy proxy = DhApi.Delayed.renderProxy;
        if (proxy == null) return;
        if (suppressed) {
            if (overrideState != OverrideState.BASE || frame < retryAt) return;
            RemixDhRenderDefinition definition;
            try {
                definition = new RemixDhRenderDefinition(
                        proxy.getRenderingApi(), proxy.getDepthRange(), proxy.getDepthDirection(),
                        proxy.isNativeRenderer(), ATLAS);
            } catch (IllegalStateException notReady) {
                return;
            }
            overrideState = OverrideState.INSTALLING;
            int currentOperation = ++operation;
            proxy.setRenderDefinitionOverrideAsync(definition, OWNER).whenComplete((result, failure) -> {
                if (currentOperation != operation) return;
                if (failure != null || result == null || !result.success) {
                    overrideState = OverrideState.BASE;
                    retryAt = frame + RETRY_FRAMES;
                    LOGGER.warn("Distant Horizons rejected the RTX Remix renderer override; "
                                    + "LOD capture will retry in {} frames: {}",
                            RETRY_FRAMES, failure != null ? failure.toString()
                                    : result != null ? result.message : "no result");
                    return;
                }
                overrideState = OverrideState.INSTALLED;
                LOGGER.info("Distant Horizons headless renderer installed");
            });
        } else if (overrideState == OverrideState.INSTALLED) {
            overrideState = OverrideState.CLEARING;
            int currentOperation = ++operation;
            proxy.clearRenderDefinitionOverrideAsync().whenComplete((result, failure) -> {
                if (currentOperation != operation) return;
                overrideState = OverrideState.BASE;
                if (failure != null || result == null || !result.success) {
                    LOGGER.warn("Distant Horizons renderer restoration reported a failure: {}",
                            failure != null ? failure.toString()
                                    : result != null ? result.message : "no result");
                } else {
                    LOGGER.info("Distant Horizons renderer restored");
                }
            });
        }
    }

    /** Any thread. Whether Remix draws the world, so that Distant Horizons draws nothing. */
    public static boolean suppressed() {
        return suppressed;
    }

    /** Whether the public renderer override is installed and DH may run its headless passes. */
    private static boolean headlessRendererInstalled() {
        return overrideState == OverrideState.INSTALLED;
    }

    /** Distant Horizons' LOD render radius in chunks, or 0 before it has started. */
    public static int lodRadiusChunks() {
        if (renderDistance == null) {
            IDhApiConfig configs = DhApi.Delayed.configs;
            if (configs == null) return 0;
            // Cached: the config getter builds a new wrapper per call.
            renderDistance = configs.graphics().chunkRenderDistance();
        }
        Integer chunks = renderDistance.getValue();
        return chunks != null ? chunks : 0;
    }

    /** A new immutable atlas image, or null when the caller already has the current generation. */
    public static AtlasSnapshot atlasSnapshotAfter(long knownGeneration) {
        DistantHorizonsAtlas.Snapshot snapshot = ATLAS.snapshotAfter(knownGeneration);
        return snapshot == null ? null : new AtlasSnapshot(
                snapshot.width(), snapshot.height(), snapshot.generation(),
                snapshot.tiles().stream().map(tile -> new AtlasTile(tile.id(), tile.rgba())).toList());
    }

    private static final class CancelRender extends DhApiBeforeRenderEvent {
        @Override
        public void beforeRender(DhApiCancelableEventParam<DhApiRenderParam> event) {
            if (suppressed && !headlessRendererInstalled()) event.cancelEvent();
        }
    }

    private static final class CancelDeferredRender extends DhApiBeforeDeferredRenderEvent {
        @Override
        public void beforeRender(DhApiCancelableEventParam<DhApiRenderParam> event) {
            if (suppressed && !headlessRendererInstalled()) event.cancelEvent();
        }
    }
}
