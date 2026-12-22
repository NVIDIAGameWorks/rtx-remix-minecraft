/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.RemixException;
import com.nvidia.rtxremix.TextureBatchEntry;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TexturePatch;
import com.nvidia.rtxremix.TexturePatchInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.minecraft.asset.RemixTexture;
import com.nvidia.rtxremix.minecraft.asset.RemixTextureStore;
import com.nvidia.rtxremix.minecraft.util.DirectBufferPool;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Named Remix textures that outlive a resource reload.
 *
 * <p>Once a material has used a texture, the runtime keeps that texture's image for as long as it runs, even after
 * the texture is destroyed. A reload that destroyed and recreated its textures would therefore add all of them to
 * GPU memory every time. An owner instead uploads each texture here under a stable name: a texture whose size,
 * format, and purpose are unchanged is overwritten in place, and only one that changed shape, or that a whole reload
 * went by without uploading, is destroyed.
 *
 * <p>A DirectX normal map is encoded here rather than by the runtime, which refuses to overwrite a normal map it
 * converted itself.
 *
 * <p>Render thread only.
 */
public final class PersistentTextures {
    private static final Logger LOGGER = LoggerFactory.getLogger(PersistentTextures.class);

    /** The runtime calls behind a texture. */
    public interface Uploader {
        /** Creates a texture, or returns null when the runtime refuses. */
        RemixTexture create(String name, byte[] pixels, int width, int height, int format, int purpose);

        /** Replaces every pixel of a texture of the same size and format; throws when the runtime refuses. */
        void overwrite(RemixTexture texture, byte[] pixels, int width, int height, int format);
    }

    private static final class Slot {
        RemixTexture texture;
        int width;
        int height;
        int format;
        int purpose;
        boolean claimed;
    }

    private final Uploader uploader;
    private final Map<String, Slot> slots = new HashMap<>();
    private boolean uploadedSinceRelease;

    public PersistentTextures(Uploader uploader) {
        this.uploader = uploader;
    }

    /** Textures created and overwritten through the Remix API. */
    public static PersistentTextures forRuntime(RemixAPI api) {
        return new PersistentTextures(new RuntimeUploader(api));
    }

    /**
     * Uploads one named texture and claims it for the reload in progress.
     *
     * @return the texture now holding the pixels, or null when the runtime refused to create one
     */
    public RemixTexture upload(String name, byte[] pixels, int width, int height, int format, int purpose) {
        if (purpose == TexturePurpose.NORMAL_DX && format == TextureFormat.RGBA8_UNORM) {
            pixels = OctahedralNormals.fromDirectX(pixels, width * height);
            format = TextureFormat.RG8_UNORM;
            purpose = TexturePurpose.NORMAL_OTH;
        }
        uploadedSinceRelease = true;
        Slot slot = slots.get(name);
        if (slot != null && canOverwrite(slot, width, height, format, purpose)) {
            try {
                uploader.overwrite(slot.texture, pixels, width, height, format);
                slot.claimed = true;
                return slot.texture;
            } catch (RuntimeException e) {
                LOGGER.warn("Could not overwrite texture {}; recreating it: {}", name, e.getMessage());
            }
        }
        if (slot != null) {
            destroy(slot);
            slots.remove(name);
        }
        RemixTexture texture = uploader.create(name, pixels, width, height, format, purpose);
        if (texture == null) {
            return null;
        }
        Slot created = new Slot();
        created.texture = texture;
        created.width = width;
        created.height = height;
        created.format = format;
        created.purpose = purpose;
        created.claimed = true;
        slots.put(name, created);
        return texture;
    }

    /**
     * Ends a reload: destroys every texture not uploaded since the previous call and keeps the rest for the next
     * reload to overwrite. A call with no upload since the previous one says nothing about which textures are still
     * wanted, so it destroys nothing.
     */
    public void releaseUnclaimed() {
        if (!uploadedSinceRelease) {
            return;
        }
        uploadedSinceRelease = false;
        Iterator<Slot> remaining = slots.values().iterator();
        while (remaining.hasNext()) {
            Slot slot = remaining.next();
            if (slot.claimed) {
                slot.claimed = false;
            } else {
                destroy(slot);
                remaining.remove();
            }
        }
    }

    public void destroyAll() {
        for (Slot slot : slots.values()) {
            destroy(slot);
        }
        slots.clear();
        uploadedSinceRelease = false;
    }

    private static boolean canOverwrite(Slot slot, int width, int height, int format, int purpose) {
        // The runtime stores a DirectX or OpenGL normal map in another encoding and refuses to patch it.
        return !slot.texture.isDeleted()
                && slot.width == width
                && slot.height == height
                && slot.format == format
                && slot.purpose == purpose
                && purpose != TexturePurpose.NORMAL_DX
                && purpose != TexturePurpose.NORMAL_OGL;
    }

    private static void destroy(Slot slot) {
        if (!slot.texture.isDeleted()) {
            slot.texture.destroy();
        }
    }

    private static final class RuntimeUploader implements Uploader {
        private final RemixAPI api;

        RuntimeUploader(RemixAPI api) {
            this.api = api;
        }

        @Override
        public RemixTexture create(String name, byte[] pixels, int width, int height, int format, int purpose) {
            ByteBuffer pixelData = DirectBufferPool.acquire(pixels.length);
            pixelData.put(pixels).flip();
            try {
                RemixTexture texture = new RemixTexture(width, height, format, purpose, pixelData);
                return RemixTextureStore.get().create(texture);
            } catch (RemixException e) {
                LOGGER.error("Failed to upload texture {}: {}", name, e.getMessage());
                return null;
            }
        }

        @Override
        public void overwrite(RemixTexture texture, byte[] pixels, int width, int height, int format) {
            ByteBuffer pixelData = DirectBufferPool.acquire(pixels.length);
            try {
                pixelData.put(pixels).flip();

                TexturePatch patch = new TexturePatch();
                patch.dstX = 0;
                patch.dstY = 0;
                patch.width = width;
                patch.height = height;
                patch.pixelData = pixelData;
                patch.rowPitch = pixels.length / height;
                patch.format = format;

                TextureBatchEntry entry = new TextureBatchEntry();
                entry.handle = texture.getHandle();
                entry.patches = new TexturePatch[] { patch };

                TexturePatchInfo info = new TexturePatchInfo();
                info.entries = new TextureBatchEntry[] { entry };
                api.updateTextureFromMemory(info);
            } finally {
                DirectBufferPool.release(pixelData);
            }
        }
    }
}
