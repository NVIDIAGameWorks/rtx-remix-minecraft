/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nvidia.rtxremix.minecraft.asset.RemixTexture;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager.AtlasData;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager.AtlasSource;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager.ImageResource;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager.SpriteData;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager.SpriteEntry;
import com.nvidia.rtxremix.minecraft.util.DirectBufferPool;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BlockAtlasTexturesTest {
    private static final int ATLAS_W = 4;
    private static final int ATLAS_H = 2;
    private static final int PIXELS = ATLAS_W * ATLAS_H;
    private static final int DEFAULT_THICKNESS = 191;
    /** Ambient occlusion in the full sprite's {@code _n} blue channel: halves the albedo. */
    private static final int AO = 128;

    /** A sprite with {@code _n} and {@code _s} sidecars (emission and subsurface data) at the atlas's left half. */
    private final SpriteEntry full = sprite("test:full", 0);
    /** A sprite with only an {@code _sss} sidecar at the right half. */
    private final SpriteEntry tinted = sprite("test:tinted", 2);
    private final List<SpriteEntry> sprites = List.of(full, tinted);

    @Test
    void sidecarsAreBakedIntoTheAtlasTextures() {
        byte[] albedo = albedo();
        byte[] original = albedo.clone();
        RecordingUploader uploader = new RecordingUploader(albedo);

        BlockAtlasTextures.build(new PersistentTextures(uploader), source(), albedo, ATLAS_W, ATLAS_H, sprites,
                DEFAULT_THICKNESS);

        assertEquals(List.of("atlas_albedo", "atlas_emissive", "atlas_height", "atlas_metallic", "atlas_normal",
                        "atlas_roughness", "atlas_sss", "atlas_sss_albedo"),
                uploader.pixelsByName.keySet().stream().sorted().toList());
        byte[] uploadedAlbedo = uploader.pixelsByName.get("atlas_albedo");
        for (int texel = 0; texel < PIXELS; texel++) {
            boolean inFull = texel % ATLAS_W < 2;
            for (int channel = 0; channel < 3; channel++) {
                int before = original[texel * 4 + channel] & 0xFF;
                assertEquals(inFull ? before * AO / 255 : before, uploadedAlbedo[texel * 4 + channel] & 0xFF,
                        "albedo texel " + texel + " channel " + channel);
            }
        }

        // Without an _sss sidecar the single-scattering albedo is the occluded albedo; with one, the sidecar.
        byte[] sssAlbedo = uploader.pixelsByName.get("atlas_sss_albedo");
        for (int texel = 0; texel < PIXELS; texel++) {
            byte[] expected = texel % ATLAS_W < 2
                    ? Arrays.copyOfRange(uploadedAlbedo, texel * 4, texel * 4 + 4)
                    : new byte[] {10, 20, 30, (byte) 255};
            assertArrayEquals(expected, Arrays.copyOfRange(sssAlbedo, texel * 4, texel * 4 + 4),
                    "single-scattering albedo texel " + texel);
        }

        // Emission is the occluded albedo scaled by the _s alpha, so it must read the albedo after occlusion.
        byte[] expectedEmissive = new byte[PIXELS * 4];
        LabPBRConverter.blitEmissive(expectedEmissive, ATLAS_W, uploadedAlbedo, surface(), 0, 0, 2, 2, 0f,
                BuiltinEmissionPolicy.gain(full.name));
        assertArrayEquals(expectedEmissive, uploader.pixelsByName.get("atlas_emissive"));
        assertTrue((expectedEmissive[0] & 0xFF) > 0, "the fixture's _s alpha must give emission");

        byte[] thickness = uploader.pixelsByName.get("atlas_sss");
        byte[] expectedThickness = new byte[PIXELS * 4];
        for (int i = 0; i < expectedThickness.length; i += 4) {
            expectedThickness[i] = expectedThickness[i + 1] = expectedThickness[i + 2] = (byte) DEFAULT_THICKNESS;
            expectedThickness[i + 3] = (byte) 255;
        }
        LabPBRConverter.blitSSS(expectedThickness, ATLAS_W, surface(), 0, 0, 2, 2);
        assertArrayEquals(expectedThickness, thickness);
        assertTrue(full.hasSSS);
        assertTrue(tinted.hasSSS);
    }

    /**
     * A block atlas of 8192x8192 texels makes every atlas-sized array 64 to 256 MB, and the game's default heap is
     * 2 GB, so the arrays must not all be alive together. The largest stage holds the albedo (4 bytes a texel) with
     * roughness, metallic, and emissive (6 bytes a texel).
     */
    @Test
    void atlasArraysAreReleasedStageByStage() {
        byte[] albedo = albedo();
        RecordingUploader uploader = new RecordingUploader(albedo);

        BlockAtlasTextures.build(new PersistentTextures(uploader), source(), albedo, ATLAS_W, ATLAS_H, sprites,
                DEFAULT_THICKNESS);

        assertEquals(8, uploader.uploads);
        assertTrue(uploader.peakReachableBytes <= 10L * PIXELS,
                "uploaded pixel arrays reachable at once: " + uploader.peakReachableBytes / PIXELS
                        + " bytes per atlas texel, at " + uploader.peakAt);
    }

    private static SpriteEntry sprite(String name, int x) {
        return new SpriteEntry(new SpriteData(name, name, x / (float) ATLAS_W, 0f, (x + 2) / (float) ATLAS_W, 1f,
                x, 0, 2, 2, null, null));
    }

    private static byte[] albedo() {
        byte[] albedo = new byte[PIXELS * 4];
        for (int i = 0; i < albedo.length; i++) {
            albedo[i] = (byte) (i % 4 == 3 ? 255 : 40 + i * 5);
        }
        return albedo;
    }

    /** {@code _s} of the full sprite: smoothness 200, metallic 100, subsurface 200, emission 127 of 254. */
    private static ImageResource surface() {
        return image(200, 100, 200, 127);
    }

    private AtlasSource source() {
        Map<String, ImageResource> variants = new HashMap<>();
        variants.put("test:full_n", image(128, 128, AO, 200));
        variants.put("test:full_s", surface());
        variants.put("test:tinted_sss", image(10, 20, 30, 255));
        return new AtlasSource() {
            @Override
            public void scanVariants() {
            }

            @Override
            public AtlasData load() {
                throw new UnsupportedOperationException();
            }

            @Override
            public ImageResource loadVariant(Object spriteId, String suffix) {
                return variants.get(spriteId + suffix);
            }

            @Override
            public void initializeAnimation(Map<String, AnimatedSpriteMaterialData> materialData,
                                            Map<Object, String> spriteNames) {
            }
        };
    }

    /** A 2x2 image of one colour, in the ABGR order sidecar pixels are read in. */
    private static ImageResource image(int r, int g, int b, int a) {
        int abgr = (a << 24) | (b << 16) | (g << 8) | r;
        return new ImageResource() {
            @Override
            public int width() {
                return 2;
            }

            @Override
            public int height() {
                return 2;
            }

            @Override
            public int color(int x, int y) {
                return abgr;
            }

            @Override
            public void close() {
            }
        };
    }

    /**
     * Keeps a copy of every uploaded texture and, at each upload, measures how many bytes of the arrays uploaded so
     * far are still reachable, the albedo included from the start.
     */
    private static final class RecordingUploader implements PersistentTextures.Uploader {
        final Map<String, byte[]> pixelsByName = new LinkedHashMap<>();
        private final byte[] albedo;
        private final List<WeakReference<byte[]>> uploaded = new ArrayList<>();
        int uploads;
        long peakReachableBytes;
        String peakAt;

        RecordingUploader(byte[] albedo) {
            this.albedo = albedo;
        }

        @Override
        public RemixTexture create(String name, byte[] pixels, int width, int height, int format, int purpose) {
            uploads++;
            pixelsByName.put(name, pixels.clone());
            long reachable = reachableBytes(pixels);
            if (reachable > peakReachableBytes) {
                peakReachableBytes = reachable;
                peakAt = name;
            }
            uploaded.add(new WeakReference<>(pixels));
            return new RemixTexture(width, height, format, purpose, DirectBufferPool.acquire(pixels.length));
        }

        @Override
        public void overwrite(RemixTexture texture, byte[] pixels, int width, int height, int format) {
            throw new UnsupportedOperationException();
        }

        private long reachableBytes(byte[] current) {
            long best = Long.MAX_VALUE;
            // A collection is asked for, not guaranteed: take the smallest of a few readings.
            for (int attempt = 0; attempt < 5; attempt++) {
                System.gc();
                long bytes = albedo.length + (current == albedo ? 0 : current.length);
                for (WeakReference<byte[]> reference : uploaded) {
                    byte[] earlier = reference.get();
                    if (earlier != null && earlier != albedo) {
                        bytes += earlier.length;
                    }
                }
                best = Math.min(best, bytes);
            }
            return best;
        }
    }
}
