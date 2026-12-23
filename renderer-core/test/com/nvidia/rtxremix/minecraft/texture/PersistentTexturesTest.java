/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.minecraft.asset.RemixTexture;
import com.nvidia.rtxremix.minecraft.util.DirectBufferPool;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PersistentTexturesTest {
    private static final int RGBA = TextureFormat.RGBA8_UNORM;
    private static final int COLOR = TexturePurpose.COLOR;

    /** Stands in for the runtime: textures are never created natively, so destroying one needs no API. */
    private static final class Recorder implements PersistentTextures.Uploader {
        final List<String> created = new ArrayList<>();
        int lastFormat;
        int lastPurpose;
        int lastLength;
        final List<RemixTexture> overwritten = new ArrayList<>();
        boolean refuseOverwrite;

        @Override
        public RemixTexture create(String name, byte[] pixels, int width, int height, int format, int purpose) {
            created.add(name);
            lastFormat = format;
            lastPurpose = purpose;
            lastLength = pixels.length;
            return new RemixTexture(width, height, format, purpose, DirectBufferPool.acquire(pixels.length));
        }

        @Override
        public void overwrite(RemixTexture texture, byte[] pixels, int width, int height, int format) {
            if (refuseOverwrite) {
                throw new IllegalStateException("refused");
            }
            lastFormat = format;
            lastLength = pixels.length;
            overwritten.add(texture);
        }
    }

    private static byte[] rgba(int width, int height) {
        return new byte[width * height * 4];
    }

    @Test
    void aReloadOfTheSameSizeOverwritesTheTextureInsteadOfCreatingAnother() {
        Recorder runtime = new Recorder();
        PersistentTextures slots = new PersistentTextures(runtime);

        RemixTexture first = slots.upload("atlas_albedo", rgba(16, 16), 16, 16, RGBA, COLOR);
        slots.releaseUnclaimed();
        RemixTexture second = slots.upload("atlas_albedo", rgba(16, 16), 16, 16, RGBA, COLOR);
        slots.releaseUnclaimed();

        assertSame(first, second);
        assertFalse(first.isDeleted());
        assertEquals(List.of("atlas_albedo"), runtime.created);
        assertEquals(List.of(first), runtime.overwritten);
    }

    @Test
    void aChangedSizeReplacesTheTexture() {
        Recorder runtime = new Recorder();
        PersistentTextures slots = new PersistentTextures(runtime);

        RemixTexture first = slots.upload("atlas_albedo", rgba(16, 16), 16, 16, RGBA, COLOR);
        RemixTexture second = slots.upload("atlas_albedo", rgba(32, 16), 32, 16, RGBA, COLOR);

        assertNotSame(first, second);
        assertTrue(first.isDeleted());
        assertFalse(second.isDeleted());
        assertTrue(runtime.overwritten.isEmpty());
    }

    @Test
    void aDirectXNormalMapIsEncodedSoAReloadCanOverwriteIt() {
        Recorder runtime = new Recorder();
        PersistentTextures slots = new PersistentTextures(runtime);

        RemixTexture first = slots.upload("atlas_normal", rgba(16, 16), 16, 16, RGBA, TexturePurpose.NORMAL_DX);
        assertEquals(TextureFormat.RG8_UNORM, runtime.lastFormat);
        assertEquals(TexturePurpose.NORMAL_OTH, runtime.lastPurpose);
        assertEquals(16 * 16 * 2, runtime.lastLength);

        slots.releaseUnclaimed();
        RemixTexture second = slots.upload("atlas_normal", rgba(16, 16), 16, 16, RGBA, TexturePurpose.NORMAL_DX);

        assertSame(first, second);
        assertEquals(List.of(first), runtime.overwritten);
        assertEquals(TextureFormat.RG8_UNORM, runtime.lastFormat);
        assertEquals(16 * 16 * 2, runtime.lastLength);
    }

    @Test
    void anOpenGlNormalMapIsReplacedBecauseTheRuntimeRefusesToOverwriteIt() {
        Recorder runtime = new Recorder();
        PersistentTextures slots = new PersistentTextures(runtime);

        RemixTexture first = slots.upload("normal", rgba(16, 16), 16, 16, RGBA, TexturePurpose.NORMAL_OGL);
        RemixTexture second = slots.upload("normal", rgba(16, 16), 16, 16, RGBA, TexturePurpose.NORMAL_OGL);

        assertNotSame(first, second);
        assertTrue(first.isDeleted());
        assertTrue(runtime.overwritten.isEmpty());
    }

    @Test
    void aReleaseWithNoUploadSinceTheLastOneKeepsEverything() {
        Recorder runtime = new Recorder();
        PersistentTextures slots = new PersistentTextures(runtime);

        RemixTexture albedo = slots.upload("entity_a_pig", rgba(16, 16), 16, 16, RGBA, COLOR);
        slots.releaseUnclaimed();
        slots.releaseUnclaimed();
        RemixTexture again = slots.upload("entity_a_pig", rgba(16, 16), 16, 16, RGBA, COLOR);

        assertSame(albedo, again);
        assertFalse(albedo.isDeleted());
    }

    @Test
    void aTextureTheReloadNoLongerUploadsIsDestroyed() {
        Recorder runtime = new Recorder();
        PersistentTextures slots = new PersistentTextures(runtime);

        RemixTexture albedo = slots.upload("atlas_albedo", rgba(16, 16), 16, 16, RGBA, COLOR);
        RemixTexture emissive = slots.upload("atlas_emissive", rgba(16, 16), 16, 16, RGBA, COLOR);
        slots.releaseUnclaimed();
        slots.upload("atlas_albedo", rgba(16, 16), 16, 16, RGBA, COLOR);
        slots.releaseUnclaimed();

        assertFalse(albedo.isDeleted());
        assertTrue(emissive.isDeleted());
    }

    @Test
    void aRefusedOverwriteFallsBackToANewTexture() {
        Recorder runtime = new Recorder();
        PersistentTextures slots = new PersistentTextures(runtime);

        RemixTexture first = slots.upload("atlas_albedo", rgba(16, 16), 16, 16, RGBA, COLOR);
        runtime.refuseOverwrite = true;
        RemixTexture second = slots.upload("atlas_albedo", rgba(16, 16), 16, 16, RGBA, COLOR);

        assertNotSame(first, second);
        assertTrue(first.isDeleted());
        assertFalse(second.isDeleted());
    }

    @Test
    void destroyAllReleasesEveryTexture() {
        Recorder runtime = new Recorder();
        PersistentTextures slots = new PersistentTextures(runtime);

        RemixTexture albedo = slots.upload("atlas_albedo", rgba(16, 16), 16, 16, RGBA, COLOR);
        RemixTexture emissive = slots.upload("atlas_emissive", rgba(16, 16), 16, 16, RGBA, COLOR);
        slots.destroyAll();

        assertTrue(albedo.isDeleted());
        assertTrue(emissive.isDeleted());
        RemixTexture again = slots.upload("atlas_albedo", rgba(16, 16), 16, 16, RGBA, COLOR);
        assertNotSame(albedo, again);
    }
}
