/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.resources.Identifier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;

/**
 * Pins how glyph pages are served beside the snapshot cache and which snapshots survive
 * the world clear. A page has no snapshot to capture: it is read live from its mirror,
 * and it belongs to the font rather than to a world. A snapshot follows its texture: it
 * survives while the texture is registered and goes when the texture does.
 */
class DynamicTextureCacheTest {

    @Test
    void aGlyphPageIsReadLiveAndOutlivesClear() {
        Identifier id = Identifier.fromNamespaceAndPath("minecraft", "default/0");
        GlyphPageMirror page = new GlyphPageMirror(false);
        DynamicTextureCache.onRegisterGlyphPage(id, page);

        assertTrue(DynamicTextureCache.isGlyphPage(id));
        DynamicTextureCache.Pixels empty = DynamicTextureCache.get(id);
        assertSame(page.data(), empty.data());
        assertEquals(GlyphPageMirror.PAGE_SIZE, empty.width());
        assertEquals(GlyphPageMirror.PAGE_SIZE, empty.height());
        assertEquals(0L, empty.version());

        page.blit(0, 0, 1, 1, 4, ByteBuffer.wrap(new byte[] {1, 2, 3, 4}), 4);
        DynamicTextureCache.Pixels written = DynamicTextureCache.get(id);
        assertSame(page.data(), written.data(), "the mirror is read through, not copied");
        assertEquals(page.version(), written.version());

        DynamicTextureCache.clear();
        assertTrue(DynamicTextureCache.isGlyphPage(id));
        assertSame(page.data(), DynamicTextureCache.get(id).data());
    }

    @Test
    void aPageReRegisteredUnderItsIdReplacesItsPredecessor() {
        Identifier id = Identifier.fromNamespaceAndPath("minecraft", "default/1");
        GlyphPageMirror replaced = new GlyphPageMirror(false);
        GlyphPageMirror fresh = new GlyphPageMirror(true);
        DynamicTextureCache.onRegisterGlyphPage(id, replaced);

        DynamicTextureCache.onRegisterGlyphPage(id, fresh);

        assertSame(fresh.data(), DynamicTextureCache.get(id).data());
    }

    @Test
    void clearKeepsTheSnapshotAndRegistrationOfALiveTexture() {
        Identifier id = Identifier.fromNamespaceAndPath("minecraft", "skins/live");
        FakeTexture texture = newTexture();
        DynamicTextureCache.onRegisterTexture(id, texture);
        try (NativeImage image = new NativeImage(1, 1, true)) {
            assertTrue(DynamicTextureCache.onUpload(texture, image, 0, 0));
        }
        DynamicTextureCache.Pixels captured = DynamicTextureCache.get(id);
        assertNotNull(captured);

        DynamicTextureCache.clear();

        DynamicTextureCache.Pixels kept = DynamicTextureCache.get(id);
        assertNotNull(kept, "a skin is uploaded once per session and cannot be re-captured");
        assertSame(captured.data(), kept.data());
        assertEquals(captured.version(), kept.version());
        try (NativeImage image = new NativeImage(1, 1, true)) {
            assertTrue(DynamicTextureCache.onUpload(texture, image, 0, 0),
                    "a registration belongs to the live texture, not to the cleared snapshots");
        }
    }

    @Test
    void clearDropsAClosedImageTextureWhileItIsStillRegistered() {
        Identifier id = Identifier.fromNamespaceAndPath("minecraft", "dynamic/closed-map");
        FakeTexture texture = registered(id);
        assertNotNull(DynamicTextureCache.get(id));

        texture.close();
        DynamicTextureCache.clear();

        assertNull(DynamicTextureCache.get(id));
    }

    @Test
    void clearKeepsALiveImageTextureWhenAClosedTextureSharesItsId() {
        Identifier id = Identifier.fromNamespaceAndPath("minecraft", "dynamic/replaced-map");
        FakeTexture closed = registered(id);
        closed.close();
        try (FakeTexture live = registered(id)) {
            DynamicTextureCache.Pixels captured = DynamicTextureCache.get(id);

            DynamicTextureCache.clear();

            assertSame(captured, DynamicTextureCache.get(id));
        }
    }

    @Test
    void capacityPruningDropsClosedImageTexturesWithoutWaitingForCollection() {
        Identifier closedId = Identifier.fromNamespaceAndPath("minecraft", "dynamic/pruned-map");
        FakeTexture closed = registered(closedId);
        closed.close();
        List<FakeTexture> live = new ArrayList<>();
        for (int i = 0; i < DynamicTextureCache.capacity(); i++) {
            live.add(registered(
                    Identifier.fromNamespaceAndPath("minecraft", "skins/closed-map-neighbour-" + i)));
        }

        assertNull(DynamicTextureCache.get(closedId));
        assertEquals(DynamicTextureCache.capacity(), live.size());
    }

    /**
     * Relies on the JVM collecting an unreachable texture; the assumption below skips the
     * test rather than failing it when a bounded {@code System.gc()} loop does not.
     */
    @Test
    void clearDropsTheSnapshotOfATextureTheGameReleased() throws InterruptedException {
        Identifier id = Identifier.fromNamespaceAndPath("minecraft", "skins/released");
        FakeTexture texture = newTexture();
        DynamicTextureCache.onRegisterTexture(id, texture);
        try (NativeImage image = new NativeImage(1, 1, true)) {
            assertTrue(DynamicTextureCache.onUpload(texture, image, 0, 0));
        }
        assertNotNull(DynamicTextureCache.get(id));

        WeakReference<FakeTexture> collected = new WeakReference<>(texture);
        texture = null;
        for (int attempt = 0; attempt < 20 && collected.get() != null; attempt++) {
            System.gc();
            Thread.sleep(10L);
        }
        assumeTrue(collected.get() == null, "the JVM did not collect the released texture");

        DynamicTextureCache.clear();

        assertNull(DynamicTextureCache.get(id),
                "a snapshot vanilla can no longer refresh has nothing to keep it alive");
    }

    @Test
    void unknownIdsHaveNoPixels() {
        Identifier id = Identifier.fromNamespaceAndPath("minecraft", "textures/entity/cow/cow.png");

        assertNull(DynamicTextureCache.get(id));
        assertFalse(DynamicTextureCache.isGlyphPage(id));
    }

    /**
     * A downloaded skin uploads once per session, so a snapshot the capacity
     * bound dropped would be gone until restart. Every texture here stays
     * strongly referenced, so none has been released and none may be pruned.
     */
    @Test
    void capacityPruningNeverDropsTheSnapshotOfALiveTexture() {
        int count = DynamicTextureCache.capacity() + 8;
        List<FakeTexture> live = new ArrayList<>(count);
        List<Identifier> ids = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Identifier id = Identifier.fromNamespaceAndPath("minecraft", "skins/crowd-" + i);
            FakeTexture texture = newTexture();
            live.add(texture);
            ids.add(id);
            DynamicTextureCache.onRegisterTexture(id, texture);
            try (NativeImage image = new NativeImage(1, 1, true)) {
                assertTrue(DynamicTextureCache.onUpload(texture, image, 0, 0));
            }
        }

        for (Identifier id : ids) {
            assertNotNull(DynamicTextureCache.get(id), id + " was pruned while its texture is live");
        }
        assertEquals(count, live.size());
    }

    /** A downloaded skin is uploaded by the factory that makes its texture, and registered after. */
    @Test
    void anImageUploadedBeforeRegistrationIsCapturedByIt() {
        Identifier id = Identifier.fromNamespaceAndPath("minecraft", "skins/uploaded-first");
        FakeTexture texture = newTexture();
        try (NativeImage image = new NativeImage(1, 1, true)) {
            image.setPixel(0, 0, 0xFF112233);
            assertFalse(DynamicTextureCache.onUpload(texture, image, 0, 0));
            DynamicTextureCache.onRegisterTexture(id, texture);
        }

        assertArrayEquals(new byte[] {0x11, 0x22, 0x33, (byte) 0xFF}, DynamicTextureCache.get(id).data());
    }

    @Test
    void anotherTexturesImageIsNotCapturedByARegistration() {
        Identifier id = Identifier.fromNamespaceAndPath("minecraft", "map/registered-first");
        try (NativeImage image = new NativeImage(1, 1, true)) {
            DynamicTextureCache.onUpload(newTexture(), image, 0, 0);
            DynamicTextureCache.onRegisterTexture(id, newTexture());
        }

        assertNull(DynamicTextureCache.get(id));
    }

    /** Armour trims are written into a shared texture one rectangle at a time. */
    @Test
    void partialWritesAccumulateInOneSnapshot() {
        Identifier id = Identifier.fromNamespaceAndPath("minecraft", "paletted/atlas_0");
        FakeTexture texture = new FakeTexture(2, 2, GpuTexture.USAGE_COPY_DST);
        DynamicTextureCache.onRegisterTexture(id, texture);
        long firstVersion;
        try (NativeImage image = new NativeImage(1, 1, true)) {
            image.setPixel(0, 0, 0xFFFFFFFF);
            DynamicTextureCache.onUpload(texture, image, 0, 0);
            firstVersion = DynamicTextureCache.get(id).version();
            image.setPixel(0, 0, 0xFF112233);
            DynamicTextureCache.onUpload(texture, image, 1, 1);
        }

        DynamicTextureCache.Pixels pixels = DynamicTextureCache.get(id);
        byte full = (byte) 0xFF;
        assertArrayEquals(
                new byte[] {full, full, full, full, 0, 0, 0, 0, 0, 0, 0, 0, 0x11, 0x22, 0x33, full},
                pixels.data());
        assertEquals(2, pixels.width());
        assertTrue(pixels.version() > firstVersion, "a partial write must reach Remix as an update");
    }

    @Test
    void aSpriteAtlasIsNeverSnapshotted() {
        Identifier id = Identifier.fromNamespaceAndPath("minecraft", "textures/atlas/blocks.png");
        FakeTexture atlas = new FakeTexture(
                2, 2, GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_RENDER_ATTACHMENT);
        DynamicTextureCache.onRegisterTexture(id, atlas);
        try (NativeImage sprite = new NativeImage(1, 1, true)) {
            assertFalse(DynamicTextureCache.onUpload(atlas, sprite, 1, 1));
        }

        assertNull(DynamicTextureCache.get(id));
    }

    private static FakeTexture newTexture() {
        return new FakeTexture(1, 1, GpuTexture.USAGE_COPY_DST);
    }

    /** A one-texel texture registered under an id and uploaded once. */
    private static FakeTexture registered(Identifier id) {
        FakeTexture texture = newTexture();
        DynamicTextureCache.onRegisterTexture(id, texture);
        try (NativeImage image = new NativeImage(1, 1, true)) {
            assertTrue(DynamicTextureCache.onUpload(texture, image, 0, 0));
        }
        return texture;
    }

    /** A GPU texture with no device behind it; the cache reads only its size, usage and liveness. */
    private static final class FakeTexture implements GpuTexture {
        private final int width;
        private final int height;
        private final int usage;
        private boolean closed;

        FakeTexture(int width, int height, int usage) {
            this.width = width;
            this.height = height;
            this.usage = usage;
        }

        @Override public int getWidth(int mipLevel) { return width; }
        @Override public int getHeight(int mipLevel) { return height; }
        @Override public int getDepthOrLayers() { return 1; }
        @Override public int getMipLevels() { return 1; }
        @Override public GpuFormat getFormat() { return GpuFormat.RGBA8_UNORM; }
        @Override public int usage() { return usage; }
        @Override public String getLabel() { return "fake"; }
        @Override public boolean isClosed() { return closed; }
        @Override public void close() { closed = true; }
    }
}
