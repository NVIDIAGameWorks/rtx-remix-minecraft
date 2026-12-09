/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TextureBatchEntry;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TexturePatch;
import com.nvidia.rtxremix.TexturePatchInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterial;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterialStore;
import com.nvidia.rtxremix.minecraft.asset.RemixTexture;
import com.nvidia.rtxremix.minecraft.asset.RemixTextureStore;
import com.nvidia.rtxremix.minecraft.lod.dh.DistantHorizonsCompat;
import com.nvidia.rtxremix.minecraft.util.DirectBufferPool;

import java.nio.ByteBuffer;
import java.util.List;

/** Render-thread owner of the per-tile textures and materials in DH's block-ratio atlas. */
final class LodMaterialPalette implements LodMaterialResolver {

    private static final int TILE_SIZE = 16;
    private static final int TILE_BYTES = TILE_SIZE * TILE_SIZE * 4;
    private static final int TILE_COUNT = 1 << 16;

    private final RemixTexture[] textures = new RemixTexture[TILE_COUNT];
    private final RemixTexture[] cutoutTextures = new RemixTexture[TILE_COUNT];
    private final RemixMaterial[] opaque = new RemixMaterial[TILE_COUNT];
    private final RemixMaterial[] transparent = new RemixMaterial[TILE_COUNT];
    private final RemixMaterial[] cutoutOpaque = new RemixMaterial[TILE_COUNT];
    private final RemixMaterial[] cutoutTransparent = new RemixMaterial[TILE_COUNT];
    private long generation;
    private int tileCount;
    private int createdTiles;
    private int updatedTiles;

    synchronized long generation() {
        return generation;
    }

    /** Applies every tile changed since the last snapshot, preserving handles for live meshes. */
    synchronized void apply(RemixAPI api, DistantHorizonsCompat.AtlasSnapshot snapshot) {
        for (DistantHorizonsCompat.AtlasTile tile : snapshot.tiles()) {
            int id = tile.id() & 0xFFFF;
            if (tile.rgba().length != TILE_BYTES) {
                throw new IllegalArgumentException("Unexpected DH atlas tile size: " + tile.rgba().length);
            }
            byte[] pixels = tile.rgba().clone();
            byte[] cutoutPixels = tile.rgba().clone();
            prepareRatioTexture(pixels, false);
            prepareRatioTexture(cutoutPixels, true);
            if (id == 0) {
                makeUntextured(pixels);
                makeUntextured(cutoutPixels);
            }
            RemixTexture texture = textures[id];
            if (texture == null || texture.isDeleted()) {
                createTile(id, pixels, cutoutPixels);
                createdTiles++;
            } else {
                update(api, texture, pixels);
                update(api, cutoutTextures[id], cutoutPixels);
                updatedTiles++;
            }
        }
        generation = snapshot.generation();
    }

    @Override
    public synchronized RemixMaterial material(int tileId, boolean translucent, boolean cutout) {
        int id = tileId & 0xFFFF;
        if (cutout) return translucent ? cutoutTransparent[id] : cutoutOpaque[id];
        return translucent ? transparent[id] : opaque[id];
    }

    synchronized boolean ready() {
        return opaque[0] != null && !opaque[0].isDeleted();
    }

    synchronized void destroy() {
        for (int i = 0; i < TILE_COUNT; i++) {
            if (opaque[i] != null && !opaque[i].isDeleted()) opaque[i].destroy();
            if (transparent[i] != null && !transparent[i].isDeleted()) transparent[i].destroy();
            if (cutoutOpaque[i] != null && !cutoutOpaque[i].isDeleted()) cutoutOpaque[i].destroy();
            if (cutoutTransparent[i] != null && !cutoutTransparent[i].isDeleted()) cutoutTransparent[i].destroy();
            if (textures[i] != null && !textures[i].isDeleted()) textures[i].destroy();
            if (cutoutTextures[i] != null && !cutoutTextures[i].isDeleted()) cutoutTextures[i].destroy();
            opaque[i] = null;
            transparent[i] = null;
            cutoutOpaque[i] = null;
            cutoutTransparent[i] = null;
            textures[i] = null;
            cutoutTextures[i] = null;
        }
        generation = 0;
        tileCount = 0;
    }

    private void createTile(int id, byte[] pixels, byte[] cutoutPixels) {
        boolean firstCreation = opaque[id] == null;
        RemixTexture texture = null;
        RemixTexture cutoutTexture = null;
        RemixMaterial opaqueMaterial = null;
        RemixMaterial transparentMaterial = null;
        RemixMaterial cutoutOpaqueMaterial = null;
        RemixMaterial cutoutTransparentMaterial = null;
        try {
            texture = createTexture(pixels);
            cutoutTexture = createTexture(cutoutPixels);
            float albedoScale = id == 0 ? 1f : 2f;
            opaqueMaterial = createMaterial(texture, false, false, albedoScale);
            transparentMaterial = createMaterial(texture, true, false, albedoScale);
            cutoutOpaqueMaterial = createMaterial(cutoutTexture, false, true, albedoScale);
            cutoutTransparentMaterial = createMaterial(cutoutTexture, true, true, albedoScale);
            textures[id] = texture;
            cutoutTextures[id] = cutoutTexture;
            opaque[id] = opaqueMaterial;
            transparent[id] = transparentMaterial;
            cutoutOpaque[id] = cutoutOpaqueMaterial;
            cutoutTransparent[id] = cutoutTransparentMaterial;
            if (firstCreation) tileCount++;
        } catch (RuntimeException | Error failure) {
            destroy(cutoutTransparentMaterial);
            destroy(cutoutOpaqueMaterial);
            destroy(transparentMaterial);
            destroy(opaqueMaterial);
            destroy(cutoutTexture);
            destroy(texture);
            throw failure;
        }
    }

    private static void destroy(com.nvidia.rtxremix.minecraft.asset.RemixAssetBase resource) {
        if (resource != null && !resource.isDeleted()) resource.destroy();
    }

    synchronized int tileCount() {
        return tileCount;
    }

    synchronized long textureBytes() {
        return (long) tileCount * TILE_BYTES * 2;
    }

    synchronized int drainCreatedTiles() {
        int count = createdTiles;
        createdTiles = 0;
        return count;
    }

    synchronized int drainUpdatedTiles() {
        int count = updatedTiles;
        updatedTiles = 0;
        return count;
    }

    /**
     * DH mixes the base with a clamped base-times-ratio result. A fixed Remix
     * material cannot put that clamp before the mix, so this precombines the
     * ratio and is exact for the overwhelmingly common alpha 0/255 texels.
     */
    static void prepareRatioTexture(byte[] rgba, boolean cutout) {
        for (int i = 0; i < rgba.length; i += 4) {
            int alpha = rgba[i + 3] & 0xFF;
            for (int channel = 0; channel < 3; channel++) {
                int ratio = rgba[i + channel] & 0xFF;
                rgba[i + channel] = (byte) ((128 * (255 - alpha) + ratio * alpha + 127) / 255);
            }
            rgba[i + 3] = (byte) (cutout && alpha == 0 ? 0 : 255);
        }
    }

    private static void makeUntextured(byte[] rgba) {
        for (int i = 0; i < rgba.length; i += 4) {
            rgba[i] = -1;
            rgba[i + 1] = -1;
            rgba[i + 2] = -1;
            rgba[i + 3] = -1;
        }
    }

    private static RemixTexture createTexture(byte[] pixels) {
        ByteBuffer data = DirectBufferPool.acquire(TILE_BYTES);
        data.put(pixels).flip();
        return RemixTextureStore.get().create(new RemixTexture(
                TILE_SIZE, TILE_SIZE, TextureFormat.RGBA8_UNORM, TexturePurpose.COLOR, data));
    }

    private static RemixMaterial createMaterial(RemixTexture texture, boolean translucent,
                                                boolean cutout, float albedoScale) {
        MaterialInfoOpaqueEXT.Builder opaque = MaterialInfoOpaqueEXT.builder()
                .albedoConstant(albedoScale, albedoScale, albedoScale)
                .roughnessConstant(0.9f)
                .metallicConstant(0f)
                .useDrawCallAlphaState(false);
        if (cutout) opaque.alphaTestType(4).alphaReferenceValue(0);
        if (translucent) {
            opaque.blendEnabled(true).blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA);
        }
        MaterialInfo info = MaterialInfo.builder()
                .albedoTexture(texture.getHandle())
                .filterMode(0)
                .wrapMode(cutout ? MaterialInfo.WRAP_MODE_CLAMP : MaterialInfo.WRAP_MODE_REPEAT,
                        cutout ? MaterialInfo.WRAP_MODE_CLAMP : MaterialInfo.WRAP_MODE_REPEAT)
                .opaqueExt(opaque.build())
                .build();
        return RemixMaterialStore.get().create(new RemixMaterial(info, List.of(texture), null));
    }

    private static void update(RemixAPI api, RemixTexture texture, byte[] pixels) {
        ByteBuffer data = DirectBufferPool.acquire(TILE_BYTES);
        try {
            data.put(pixels).flip();
            TexturePatch patch = new TexturePatch();
            patch.dstX = 0;
            patch.dstY = 0;
            patch.width = TILE_SIZE;
            patch.height = TILE_SIZE;
            patch.pixelData = data;
            patch.rowPitch = TILE_SIZE * 4;
            patch.format = TextureFormat.RGBA8_UNORM;

            TextureBatchEntry entry = new TextureBatchEntry();
            entry.handle = texture.getHandle();
            entry.patches = new TexturePatch[] { patch };

            TexturePatchInfo info = new TexturePatchInfo();
            info.entries = new TextureBatchEntry[] { entry };
            api.updateTextureFromMemory(info);
        } finally {
            DirectBufferPool.release(data);
        }
    }
}
