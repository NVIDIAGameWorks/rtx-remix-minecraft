/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nvidia.rtxremix.ErrorCode;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.minecraft.RenderOrigin;
import com.nvidia.rtxremix.minecraft.asset.RemixTexture;
import com.nvidia.rtxremix.minecraft.texture.PersistentTextures;
import com.nvidia.rtxremix.minecraft.util.DirectBufferPool;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The runtime keeps the image of a destroyed texture that a material used, so the submitter must overwrite an
 * entity texture on a reload, not destroy and recreate it.
 */
class RemixEntitySubmitterTextureLifetimeTest {
    private static final EntityTextureKey CREEPER =
            EntityTextureKey.of("minecraft", "textures/entity/creeper/creeper.png");

    private RemixEntitySubmitter submitter;

    @BeforeEach
    void createSubmitter() {
        // Textures are never created natively, so destroying one needs no API.
        PersistentTextures uncreated = new PersistentTextures(new PersistentTextures.Uploader() {
            @Override
            public RemixTexture create(String name, byte[] pixels, int width, int height, int format, int purpose) {
                return new RemixTexture(width, height, format, purpose, DirectBufferPool.acquire(pixels.length));
            }

            @Override
            public void overwrite(RemixTexture texture, byte[] pixels, int width, int height, int format) {
            }
        });
        submitter = new RemixEntitySubmitter(
                null,
                null,
                EntityTestAdapters.NO_TEXTURES,
                EntityTestAdapters.NO_PLATFORM,
                new RenderOrigin((ox, oy, oz) -> ErrorCode.SUCCESS),
                uncreated);
    }

    @Test
    void reloadsAndInvalidationsKeepAnEntityTextureAndCloseDestroysIt() throws Exception {
        RemixTexture albedo = uploadCreeperSet();

        invalidate(CREEPER);
        assertFalse(albedo.isDeleted());
        assertSame(albedo, uploadCreeperSet());

        submitter.reloadMaterials();
        assertFalse(albedo.isDeleted());
        assertSame(albedo, uploadCreeperSet());

        submitter.close();
        assertTrue(albedo.isDeleted());
    }

    @Test
    void aTextureThatAWholeWorldNeverUsedIsDestroyedWhenThatWorldIsLeft() throws Exception {
        RemixTexture albedo = uploadCreeperSet();

        submitter.clear();
        assertFalse(albedo.isDeleted());

        upload("entity_a_minecraft:textures/entity/pig/pig.png");
        submitter.clear();
        assertTrue(albedo.isDeleted());

        submitter.close();
    }

    /** Uploads the creeper albedo and registers a texture set that owns it, as building its material does. */
    private RemixTexture uploadCreeperSet() throws Exception {
        RemixTexture albedo = upload("entity_a_" + CREEPER);
        Class<?> setClass = Class.forName(RemixEntitySubmitter.class.getName() + "$EntityTextureSet");
        Constructor<?> constructor = setClass.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object set = constructor.newInstance();
        Method own = setClass.getDeclaredMethod("own", RemixTexture.class);
        own.setAccessible(true);
        own.invoke(set, albedo);
        Field sets = RemixEntitySubmitter.class.getDeclaredField("textureSets");
        sets.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<EntityTextureKey, Object> textureSets = (Map<EntityTextureKey, Object>) sets.get(submitter);
        textureSets.put(CREEPER, set);
        return albedo;
    }

    private RemixTexture upload(String name) throws Exception {
        Method upload = RemixEntitySubmitter.class.getDeclaredMethod(
                "uploadPixels", String.class, byte[].class, int.class, int.class, int.class, int.class);
        upload.setAccessible(true);
        return (RemixTexture) upload.invoke(
                submitter, name, new byte[4], 1, 1, TextureFormat.RGBA8_UNORM, TexturePurpose.COLOR);
    }

    private void invalidate(EntityTextureKey textureId) throws Exception {
        Method invalidate = RemixEntitySubmitter.class.getDeclaredMethod(
                "invalidateMaterialTexture", EntityTextureKey.class);
        invalidate.setAccessible(true);
        invalidate.invoke(submitter, textureId);
    }
}
