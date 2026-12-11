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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

/** Render-thread owner of DH's ratio atlas and the four draw-state materials that share it. */
final class LodMaterialPalette implements LodMaterialResolver {

    private static final int TILE_SIZE = 16;
    private static final int TILE_BYTES = TILE_SIZE * TILE_SIZE * 4;

    private final BitSet presentTiles = new BitSet(1 << 16);
    private RemixTexture texture;
    private RemixTexture cutoutTexture;
    private RemixMaterial opaque;
    private RemixMaterial transparent;
    private RemixMaterial cutoutOpaque;
    private RemixMaterial cutoutTransparent;
    private LodAtlasLayout layout;
    private long generation;
    private int createdTiles;
    private int updatedTiles;

    synchronized long generation() {
        return generation;
    }

    /** Applies every tile changed since the last snapshot. A changed layout needs a mesh rebuild first. */
    synchronized void apply(RemixAPI api, DistantHorizonsCompat.AtlasSnapshot snapshot) {
        validate(snapshot);
        if (layout == null) {
            createAtlas(snapshot);
        } else {
            if (!matchesLayout(snapshot.width(), snapshot.height())) {
                throw new IllegalStateException("DH ratio atlas changed size without rebuilding LOD meshes");
            }
            patchAtlas(api, snapshot);
        }
        generation = snapshot.generation();
    }

    @Override
    public synchronized RemixMaterial material(boolean translucent, boolean cutout) {
        if (cutout) return translucent ? cutoutTransparent : cutoutOpaque;
        return translucent ? transparent : opaque;
    }

    @Override
    public synchronized boolean hasMaterial(int tileId) {
        return ready() && presentTiles.get(tileId & 0xFFFF);
    }

    @Override
    public synchronized LodAtlasLayout layout() {
        if (layout == null) throw new IllegalStateException("DH ratio atlas is not ready");
        return layout;
    }

    synchronized boolean ready() {
        return opaque != null && !opaque.isDeleted() && presentTiles.get(0);
    }

    synchronized boolean hasAtlas() {
        return layout != null;
    }

    synchronized boolean matchesLayout(int width, int height) {
        return layout != null && layout.width() == width && layout.height() == height;
    }

    synchronized void destroy() {
        destroy(cutoutTransparent);
        destroy(cutoutOpaque);
        destroy(transparent);
        destroy(opaque);
        destroy(cutoutTexture);
        destroy(texture);
        cutoutTransparent = null;
        cutoutOpaque = null;
        transparent = null;
        opaque = null;
        cutoutTexture = null;
        texture = null;
        layout = null;
        presentTiles.clear();
        generation = 0;
    }

    private void createAtlas(DistantHorizonsCompat.AtlasSnapshot snapshot) {
        RemixTexture texture = null;
        RemixTexture cutoutTexture = null;
        RemixMaterial opaqueMaterial = null;
        RemixMaterial transparentMaterial = null;
        RemixMaterial cutoutOpaqueMaterial = null;
        RemixMaterial cutoutTransparentMaterial = null;
        int bytes = Math.multiplyExact(Math.multiplyExact(snapshot.width(), snapshot.height()), 4);
        ByteBuffer pixels = DirectBufferPool.acquire(bytes);
        ByteBuffer cutoutPixels = DirectBufferPool.acquire(bytes);
        try {
            clear(pixels, bytes);
            clear(cutoutPixels, bytes);
            for (DistantHorizonsCompat.AtlasTile tile : snapshot.tiles()) {
                byte[][] variants = variants(tile);
                putTile(pixels, snapshot.width(), tile.id(), variants[0]);
                putTile(cutoutPixels, snapshot.width(), tile.id(), variants[1]);
            }
            pixels.position(0).limit(bytes);
            cutoutPixels.position(0).limit(bytes);
            texture = createTexture(snapshot.width(), snapshot.height(), pixels);
            pixels = null;
            cutoutTexture = createTexture(snapshot.width(), snapshot.height(), cutoutPixels);
            cutoutPixels = null;
            opaqueMaterial = createMaterial(texture, false, false);
            transparentMaterial = createMaterial(texture, true, false);
            cutoutOpaqueMaterial = createMaterial(cutoutTexture, false, true);
            cutoutTransparentMaterial = createMaterial(cutoutTexture, true, true);
            this.texture = texture;
            this.cutoutTexture = cutoutTexture;
            opaque = opaqueMaterial;
            transparent = transparentMaterial;
            cutoutOpaque = cutoutOpaqueMaterial;
            cutoutTransparent = cutoutTransparentMaterial;
            layout = new LodAtlasLayout(snapshot.width(), snapshot.height());
            for (DistantHorizonsCompat.AtlasTile tile : snapshot.tiles()) {
                presentTiles.set(tile.id() & 0xFFFF);
            }
            createdTiles += snapshot.tiles().size();
        } catch (RuntimeException | Error failure) {
            destroy(cutoutTransparentMaterial);
            destroy(cutoutOpaqueMaterial);
            destroy(transparentMaterial);
            destroy(opaqueMaterial);
            destroy(cutoutTexture);
            destroy(texture);
            throw failure;
        } finally {
            DirectBufferPool.release(pixels);
            DirectBufferPool.release(cutoutPixels);
        }
    }

    private static void destroy(com.nvidia.rtxremix.minecraft.asset.RemixAssetBase resource) {
        if (resource != null && !resource.isDeleted()) resource.destroy();
    }

    synchronized int tileCount() {
        return presentTiles.cardinality();
    }

    synchronized long textureBytes() {
        return layout == null ? 0 : (long) layout.width() * layout.height() * 4 * 2;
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

    private static void validate(DistantHorizonsCompat.AtlasSnapshot snapshot) {
        new LodAtlasLayout(snapshot.width(), snapshot.height());
        int capacity = LodAtlasLayout.TILES_PER_ROW * (snapshot.height() / TILE_SIZE);
        for (DistantHorizonsCompat.AtlasTile tile : snapshot.tiles()) {
            int id = tile.id() & 0xFFFF;
            if (id >= capacity) {
                throw new IllegalArgumentException("DH atlas tile " + id + " is outside "
                        + snapshot.width() + "x" + snapshot.height());
            }
            if (tile.rgba().length != TILE_BYTES) {
                throw new IllegalArgumentException("Unexpected DH atlas tile size: "
                        + tile.rgba().length);
            }
        }
    }

    private void patchAtlas(RemixAPI api, DistantHorizonsCompat.AtlasSnapshot snapshot) {
        int count = snapshot.tiles().size();
        if (count == 0) return;
        ByteBuffer data = DirectBufferPool.acquire(Math.multiplyExact(count, TILE_BYTES * 2));
        try {
            TexturePatch[] patches = new TexturePatch[count];
            TexturePatch[] cutoutPatches = new TexturePatch[count];
            for (int i = 0; i < count; i++) {
                DistantHorizonsCompat.AtlasTile tile = snapshot.tiles().get(i);
                byte[][] variants = variants(tile);
                int offset = i * TILE_BYTES;
                int cutoutOffset = (count + i) * TILE_BYTES;
                data.put(offset, variants[0]);
                data.put(cutoutOffset, variants[1]);
                patches[i] = patch(tile.id(), slice(data, offset));
                cutoutPatches[i] = patch(tile.id(), slice(data, cutoutOffset));
            }
            TexturePatchInfo info = new TexturePatchInfo();
            info.entries = batchEntries(
                    texture.getHandle(), patches,
                    cutoutTexture.getHandle(), cutoutPatches);
            api.updateTextureFromMemory(info);
            for (DistantHorizonsCompat.AtlasTile tile : snapshot.tiles()) {
                int id = tile.id() & 0xFFFF;
                if (presentTiles.get(id)) updatedTiles++;
                else createdTiles++;
                presentTiles.set(id);
            }
        } finally {
            DirectBufferPool.release(data);
        }
    }

    static TextureBatchEntry[] batchEntries(long textureHandle, TexturePatch[] patches,
                                             long cutoutTextureHandle, TexturePatch[] cutoutPatches) {
        if (patches.length != cutoutPatches.length) {
            throw new IllegalArgumentException("Atlas variants have different patch counts");
        }
        List<TextureBatchEntry> entries = new ArrayList<>();
        appendPatchRuns(entries, textureHandle, patches);
        appendPatchRuns(entries, cutoutTextureHandle, cutoutPatches);
        return entries.toArray(TextureBatchEntry[]::new);
    }

    private static void appendPatchRuns(List<TextureBatchEntry> entries, long handle,
                                        TexturePatch[] patches) {
        int start = 0;
        while (start < patches.length) {
            int end = start + 1;
            while (end < patches.length
                    && patches[end].dstY == patches[end - 1].dstY
                    && patches[end].dstX == patches[end - 1].dstX + TILE_SIZE) {
                end++;
            }
            TextureBatchEntry entry = new TextureBatchEntry();
            entry.handle = handle;
            entry.patches = Arrays.copyOfRange(patches, start, end);
            entries.add(entry);
            start = end;
        }
    }

    private static byte[][] variants(DistantHorizonsCompat.AtlasTile tile) {
        byte[] pixels = tile.rgba().clone();
        byte[] cutoutPixels = tile.rgba().clone();
        prepareRatioTexture(pixels, false);
        prepareRatioTexture(cutoutPixels, true);
        if ((tile.id() & 0xFFFF) == 0) {
            makeUntextured(pixels);
            makeUntextured(cutoutPixels);
        }
        return new byte[][] {pixels, cutoutPixels};
    }

    private static TexturePatch patch(int tileId, ByteBuffer pixels) {
        int id = tileId & 0xFFFF;
        TexturePatch patch = new TexturePatch();
        patch.dstX = id % LodAtlasLayout.TILES_PER_ROW * TILE_SIZE;
        patch.dstY = id / LodAtlasLayout.TILES_PER_ROW * TILE_SIZE;
        patch.width = TILE_SIZE;
        patch.height = TILE_SIZE;
        patch.pixelData = pixels;
        patch.rowPitch = TILE_SIZE * 4;
        patch.format = TextureFormat.RGBA8_UNORM;
        return patch;
    }

    private static ByteBuffer slice(ByteBuffer data, int offset) {
        ByteBuffer view = data.duplicate();
        view.position(offset).limit(offset + TILE_BYTES);
        return view.slice();
    }

    private static void clear(ByteBuffer data, int bytes) {
        for (int offset = 0; offset < bytes; offset += Long.BYTES) {
            data.putLong(offset, 0L);
        }
    }

    private static void putTile(ByteBuffer atlas, int width, int tileId, byte[] pixels) {
        int id = tileId & 0xFFFF;
        int x = id % LodAtlasLayout.TILES_PER_ROW * TILE_SIZE;
        int y = id / LodAtlasLayout.TILES_PER_ROW * TILE_SIZE;
        int rowBytes = TILE_SIZE * 4;
        for (int row = 0; row < TILE_SIZE; row++) {
            atlas.put(((y + row) * width + x) * 4, pixels, row * rowBytes, rowBytes);
        }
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

    static void makeUntextured(byte[] rgba) {
        for (int i = 0; i < rgba.length; i += 4) {
            // Every shared-atlas material has albedo scale 2, so half gray is neutral.
            rgba[i] = (byte) 128;
            rgba[i + 1] = (byte) 128;
            rgba[i + 2] = (byte) 128;
            rgba[i + 3] = -1;
        }
    }

    private static RemixTexture createTexture(int width, int height, ByteBuffer data) {
        return RemixTextureStore.get().create(new RemixTexture(
                width, height, TextureFormat.RGBA8_UNORM, TexturePurpose.COLOR, data));
    }

    private static RemixMaterial createMaterial(RemixTexture texture, boolean translucent,
                                                boolean cutout) {
        MaterialInfoOpaqueEXT.Builder opaque = MaterialInfoOpaqueEXT.builder()
                .albedoConstant(2f, 2f, 2f)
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
                .wrapMode(MaterialInfo.WRAP_MODE_CLAMP, MaterialInfo.WRAP_MODE_CLAMP)
                .opaqueExt(opaque.build())
                .build();
        return RemixMaterialStore.get().create(new RemixMaterial(info, List.of(texture), null));
    }
}
