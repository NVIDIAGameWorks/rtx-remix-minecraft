/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod.dh;

import com.seibel.distanthorizons.api.enums.config.EDhApiDepthDirection;
import com.seibel.distanthorizons.api.enums.config.EDhApiDepthRange;
import com.seibel.distanthorizons.api.enums.config.EDhApiRenderingApi;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.AbstractDhApiRenderDefinition;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiAntiAliasRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiBlockTextureAtlas;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiDebugWireframeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiFarFadeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiFogRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiGenericRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiMetaRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiSsaoRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiTerrainRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiTestTriangleRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiVanillaFadeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiGenericObjectVertexBufferContainer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiTerrainBufferContainer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiTerrainContainerUniformBufferWrapper;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiVertexBufferWrapper;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.render.DhApiRenderableBox;
import com.seibel.distanthorizons.api.objects.render.IDebugBox;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * Headless DH renderer. DH continues selecting and building LODs, but its GPU-facing
 * objects become no-ops while Remix owns presentation. The atlas remains live because
 * DH writes its block-ratio tiles through the public renderer API.
 */
final class RemixDhRenderDefinition extends AbstractDhApiRenderDefinition {

    private static final IDhApiMetaRenderer META = new IDhApiMetaRenderer() {
        @Override public void runRenderPassSetup(DhApiRenderParam params) {}
        @Override public void runRenderPassCleanup(DhApiRenderParam params) {}
        @Override public void copyToMcTexture(DhApiRenderParam params) {}
        @Override public void clearDhDepthAndColorTextures(DhApiRenderParam params) {}
    };
    private static final IDhApiTerrainRenderer TERRAIN = (params, pass, containers) -> {};
    private static final IDhApiSsaoRenderer SSAO = params -> {};
    private static final IDhApiFogRenderer FOG = (params, fog) -> {};
    private static final IDhApiFarFadeRenderer FAR_FADE = params -> {};
    private static final IDhApiAntiAliasRenderer ANTI_ALIAS = params -> {};
    private static final IDhApiVanillaFadeRenderer VANILLA_FADE = params -> {};
    private static final IDhApiTestTriangleRenderer TEST_TRIANGLE = params -> {};
    private static final IDhApiDebugWireframeRenderer DEBUG = new IDhApiDebugWireframeRenderer() {
        @Override public void beginRenderBatch(DhApiRenderParam params) {}
        @Override public void renderBox(IDebugBox box) {}
        @Override public void endRenderBatch(DhApiRenderParam params) {}
    };
    private static final IDhApiGenericRenderer GENERIC = new IDhApiGenericRenderer() {
        @Override public void preRender(DhApiRenderParam params) {}
        @Override public void render(DhApiRenderParam params,
                                     com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderableBoxGroup group) {}
        @Override public void postRender(DhApiRenderParam params) {}
        @Override public void close() {}
    };

    private final EDhApiRenderingApi renderApi;
    private final EDhApiDepthRange depthRange;
    private final EDhApiDepthDirection depthDirection;
    private final boolean nativeRenderer;
    private final DistantHorizonsAtlas atlas;

    RemixDhRenderDefinition(EDhApiRenderingApi renderApi, EDhApiDepthRange depthRange,
                            EDhApiDepthDirection depthDirection, boolean nativeRenderer,
                            DistantHorizonsAtlas atlas) {
        this.renderApi = renderApi;
        this.depthRange = depthRange;
        this.depthDirection = depthDirection;
        this.nativeRenderer = nativeRenderer;
        this.atlas = atlas;
    }

    @Override public String getName() { return "RTX Remix"; }
    @Override public EDhApiDepthDirection getDepthDirection() { return depthDirection; }
    @Override public EDhApiDepthRange getDepthRange() { return depthRange; }
    @Override public EDhApiRenderingApi getRenderApi() { return renderApi; }
    @Override public boolean isNativeRenderer() { return nativeRenderer; }
    @Override public EDhApiTerrainVertexFormat getTerrainVertexFormat() {
        return EDhApiTerrainVertexFormat.POS_META_COLOR_MATERIAL_NORMAL_TEXTURE_OFFSET;
    }

    @Override public IDhApiMetaRenderer getMetaRenderer() { return META; }
    @Override public IDhApiTerrainRenderer getTerrainRenderer() { return TERRAIN; }
    @Override public IDhApiSsaoRenderer getSsaoRenderer() { return SSAO; }
    @Override public IDhApiFogRenderer getFogRenderer() { return FOG; }
    @Override public IDhApiFarFadeRenderer getFarFadeRenderer() { return FAR_FADE; }
    @Override public IDhApiAntiAliasRenderer getAntiAliasRenderer() { return ANTI_ALIAS; }
    @Override public IDhApiDebugWireframeRenderer getDebugWireframeRenderer() { return DEBUG; }
    @Override public IDhApiVanillaFadeRenderer getVanillaFadeRenderer() { return VANILLA_FADE; }
    @Override public IDhApiTestTriangleRenderer getTestTriangleRenderer() { return TEST_TRIANGLE; }
    @Override public IDhApiGenericRenderer getGenericRenderer() { return GENERIC; }
    @Override public IDhApiBlockTextureAtlas getTextureAtlasWrapper() { return atlas; }

    @Override public IDhApiVertexBufferWrapper createVboWrapper(String name) {
        return new NoOpVertexBuffer();
    }

    @Override public IDhApiTerrainContainerUniformBufferWrapper createLodContainerUniformWrapper() {
        return new IDhApiTerrainContainerUniformBufferWrapper() {
            @Override public void tryUpload(IDhApiTerrainBufferContainer bufferContainer) {}
            @Override public void close() {}
        };
    }

    @Override public IDhApiGenericObjectVertexBufferContainer createGenericObjectVboContainer() {
        return new NoOpGenericBuffer();
    }

    private static final class NoOpVertexBuffer implements IDhApiVertexBufferWrapper {
        private int vertexCount;

        @Override public void uploadVertexBuffer(ByteBuffer buffer, int vertexCount) {
            this.vertexCount = vertexCount;
        }
        @Override public void uploadIndexBuffer(ByteBuffer buffer, int vertexCount) {}
        @Override public int getVertexCount() { return vertexCount; }
        @Override public void close() { vertexCount = 0; }
    }

    private static final class NoOpGenericBuffer implements IDhApiGenericObjectVertexBufferContainer {
        private EState state = EState.NEW;

        @Override public void uploadDataToGpu() {}
        @Override public void updateCpuSideVertexData(List<DhApiRenderableBox> boxes) {}
        @Override public EState getState() { return state; }
        @Override public void setState(EState state) { this.state = state; }
        @Override public void close() { state = EState.ERROR; }
    }
}
