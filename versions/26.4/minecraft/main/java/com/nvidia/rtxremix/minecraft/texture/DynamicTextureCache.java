/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.renderpearl.api.textures.GpuTexture;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.resources.Identifier;

/**
 * Pixel cache for dynamic textures (maps, player skins, etc.) that are not
 * accessible through the resource manager.
 *
 * <p>Since 26.4 a registered texture is only a handle on a {@link GpuTexture}, and every
 * image reaches one through {@code NativeImage.writeToGpuTexture}. {@code
 * NativeImageUploadMixin} reports those writes to {@link #onUpload}, and {@code
 * TextureManagerMixin} records which id a GPU texture is registered under. The two come in
 * either order: a map registers first and uploads on every change, while a downloaded skin
 * uploads once and registers right after, so the last image written to an unregistered
 * texture is remembered until then. The paletted textures of armour trims are written one
 * rectangle at a time and accumulate in one snapshot.
 *
 * <p>Font glyph pages are served here too but never snapshotted: Minecraft assembles a
 * page on the GPU one glyph at a time and {@link GlyphPageMirror} follows along, so
 * {@link #get} reads the page's mirror live. A page belongs to the font, not to a world,
 * so {@link #clear} leaves the pages alone.
 *
 * <p>A snapshot follows its texture rather than the world: {@link #clear} drops the
 * pixels of textures the game has itself released and keeps live registrations,
 * and the capacity bound evicts released textures only, oldest first, so it is a soft
 * bound while live textures alone exceed it. Vanilla memoises a downloaded skin for the
 * whole client session and uploads it exactly once, so a snapshot dropped for any reason
 * other than its texture's release would never be captured again and the player would
 * render with the default skin until the game restarts. {@link #TEXTURE_IDS} holds its
 * keys weakly, and a closed GPU texture also counts as released.
 *
 * <p>Versions are monotonic for the life of the process. Consumers keep the version they
 * last applied and compare it against the current one, so a counter reset would let a
 * snapshot that outlived a clear mask the upload that follows it.
 */
public final class DynamicTextureCache {

    public record Pixels(byte[] data, int width, int height, long version) {}

    private static final int DEFAULT_MAX_CACHE_ENTRIES = 256;
    private static final int MAX_CACHE_ENTRIES = Math.max(32,
            Integer.getInteger("rtxremix.dynamicTextureCache.maxEntries", DEFAULT_MAX_CACHE_ENTRIES));

    /** Completed pixel cache keyed by texture identifier, in access order so pruning is LRU. */
    private static final Map<Identifier, Pixels> CACHE =
            Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true));

    /** Glyph pages by texture id; see the class comment for why they sit apart from {@link #CACHE}. */
    private static final Map<Identifier, GlyphPageMirror> GLYPH_PAGES =
            Collections.synchronizedMap(new HashMap<>());

    /** The id each GPU texture is registered under; GPU textures compare by identity. */
    private static final Map<GpuTexture, Identifier> TEXTURE_IDS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static long nextVersion = 1L;

    /** The last image written whole to a texture with no id, for the registration that may follow. */
    private static WeakReference<GpuTexture> unregisteredTexture = new WeakReference<>(null);
    private static WeakReference<NativeImage> unregisteredImage = new WeakReference<>(null);

    // ---- Called from TextureManagerMixin ----

    /**
     * Records the id a GPU texture is registered under and drops the pixels of the texture
     * that held the id before. An image just written to the texture is captured now: its
     * owner closes it only after registering. The mapping stays live so later uploads
     * replace the cached pixels.
     *
     * <p>Sprite atlases are registered the same way but are not dynamic textures: the atlas
     * sources copy them, and a snapshot here would hold every sprite twice. They are the
     * registered textures the GPU draws into, for sprite animation.
     */
    public static void onRegisterTexture(Identifier id, GpuTexture texture) {
        if ((texture.usage() & GpuTexture.USAGE_RENDER_ATTACHMENT) != 0) return;
        TEXTURE_IDS.put(texture, id);
        CACHE.remove(id);
        NativeImage image = unregisteredImage.get();
        if (unregisteredTexture.get() == texture && image != null && !image.isClosed()) {
            store(id, extractPixels(image));
        }
        unregisteredTexture.clear();
        unregisteredImage.clear();
    }

    /** Registers the mirror of a glyph page under the id {@code FontStorage} gave it. */
    public static void onRegisterGlyphPage(Identifier id, GlyphPageMirror page) {
        GLYPH_PAGES.put(id, page);
    }

    // ---- Called from NativeImageUploadMixin ----

    /**
     * Captures an image written at {@code x, y} of a texture's top mip level. Only RGBA
     * images are kept: glyph pages have their mirrors, and nothing else dynamic is grey.
     *
     * @return true if the texture was registered and pixels were stored
     */
    public static boolean onUpload(GpuTexture texture, NativeImage image, int x, int y) {
        if (image.format().components() != 4) return false;
        int width = texture.getWidth(0);
        int height = texture.getHeight(0);
        boolean whole = x == 0 && y == 0 && image.getWidth() == width && image.getHeight() == height;
        Identifier id = TEXTURE_IDS.get(texture);
        if (id == null) {
            if (whole) {
                unregisteredTexture = new WeakReference<>(texture);
                unregisteredImage = new WeakReference<>(image);
            }
            return false;
        }
        if (isGlyphPage(id)) return false;
        if (whole) {
            store(id, extractPixels(image));
            return true;
        }
        Pixels current = CACHE.get(id);
        byte[] data = current == null ? new byte[width * height * 4] : current.data();
        copyPixels(image, data, width, x, y);
        store(id, new Pixels(data, width, height, allocateVersion()));
        return true;
    }

    /** The number of snapshots above which released textures are pruned. */
    static int capacity() {
        return MAX_CACHE_ENTRIES;
    }

    // ---- Public accessors ----

    /** The current pixels of a snapshotted texture or a glyph page, or null for anything else. */
    public static Pixels get(Identifier id) {
        Pixels snapshot = CACHE.get(id);
        if (snapshot != null) {
            return snapshot;
        }
        GlyphPageMirror page = GLYPH_PAGES.get(id);
        return page == null
                ? null
                : new Pixels(page.data(), GlyphPageMirror.PAGE_SIZE, GlyphPageMirror.PAGE_SIZE,
                        page.version());
    }

    public static boolean isGlyphPage(Identifier id) {
        return GLYPH_PAGES.containsKey(id);
    }

    /** Drops the snapshots of released textures; live registrations and glyph pages stay. */
    public static void clear() {
        Set<Identifier> liveIds = liveTextureIds();
        synchronized (CACHE) {
            CACHE.keySet().retainAll(liveIds);
        }
    }

    // ---- Internal helpers ----

    /**
     * Stores a snapshot and, above capacity, prunes the snapshots of released
     * textures oldest first. A live texture's snapshot is never pruned: its
     * pixels cannot be captured again.
     */
    private static void store(Identifier id, Pixels pixels) {
        CACHE.put(id, pixels);
        if (CACHE.size() <= MAX_CACHE_ENTRIES) {
            return;
        }
        Set<Identifier> liveIds = liveTextureIds();
        synchronized (CACHE) {
            Iterator<Identifier> snapshots = CACHE.keySet().iterator();
            while (CACHE.size() > MAX_CACHE_ENTRIES && snapshots.hasNext()) {
                if (!liveIds.contains(snapshots.next())) {
                    snapshots.remove();
                }
            }
        }
    }

    private static Set<Identifier> liveTextureIds() {
        Set<Identifier> liveIds = new HashSet<>();
        synchronized (TEXTURE_IDS) {
            for (var entry : TEXTURE_IDS.entrySet()) {
                if (!entry.getKey().isClosed()) {
                    liveIds.add(entry.getValue());
                }
            }
        }
        return liveIds;
    }

    private static Pixels extractPixels(NativeImage image) {
        int w = image.getWidth();
        int h = image.getHeight();
        byte[] out = new byte[w * h * 4];
        copyPixels(image, out, w, 0, 0);
        return new Pixels(out, w, h, allocateVersion());
    }

    private static void copyPixels(NativeImage image, byte[] out, int outWidth, int left, int top) {
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int abgr = image.getPixelABGR(x, y);
                int idx = ((top + y) * outWidth + left + x) * 4;
                out[idx]     = (byte)  (abgr         & 0xFF);
                out[idx + 1] = (byte) ((abgr >>  8)  & 0xFF);
                out[idx + 2] = (byte) ((abgr >> 16)  & 0xFF);
                out[idx + 3] = (byte) ((abgr >> 24)  & 0xFF);
            }
        }
    }

    private static synchronized long allocateVersion() {
        return nextVersion++;
    }

    private DynamicTextureCache() {}
}
