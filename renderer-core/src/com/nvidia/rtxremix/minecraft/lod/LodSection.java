/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod;

import com.nvidia.rtxremix.minecraft.asset.RemixInstance;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Remix's view of one section an LOD mod renders. The mod's threads publish
 * new geometry, whether the section is drawn, and its closing through the
 * {@code publish*} methods; {@link LodTerrain} picks the changes up on the
 * render thread. A section sits in the dirty queue at most once, so the queue
 * is bounded by the mod's live sections. Every other field belongs to the
 * render thread.
 */
public final class LodSection {

    /** Set by {@link LodTerrain} on the render thread; while false nothing is copied. */
    static volatile boolean capturing;

    private static final ConcurrentLinkedQueue<LodSection> DIRTY = new ConcurrentLinkedQueue<>();
    private static final AtomicLong GEOMETRY_PUBLICATIONS = new AtomicLong();
    private static final AtomicLong GEOMETRY_COPY_BYTES = new AtomicLong();
    private static final AtomicLong PENDING_GEOMETRY_REPLACED = new AtomicLong();

    final int minX;
    final int minY;
    final int minZ;
    final int width;

    private final AtomicReference<LodGeometry> pending = new AtomicReference<>();
    private final AtomicBoolean queued = new AtomicBoolean();
    volatile boolean enabled;
    volatile boolean closed;

    // Render thread only.
    LodGeometry geometry;
    RemixInstance instance;
    /**
     * The section's water, apart from its ground so it can be cut again in the frame Minecraft's
     * terrain takes a chunk ({@link LodTerrain}).
     */
    RemixInstance waterInstance;
    boolean shown;
    /** The mesh data of both instances. */
    long installedBytes;
    long waterBytes;
    int groundSurfaces;
    int waterSurfaces;
    /** The size of the last mesh built for the section, or 0 before one has been. */
    long meshBytes;
    long clipSignature;
    /** The clip the water is cut to, which runs ahead of the ground's while a build is in flight. */
    long waterSignature;
    int serial;
    int liveIndex = -1;
    boolean inBuildQueue;
    /** Whether a mesh of the section's geometry has been installed, an empty one included. */
    boolean installed;
    /** Whether the section lies past what the mesh budget draws, so it waits unbuilt. */
    boolean starved;
    /**
     * Whether the mod hides the section and nothing draws it, so it holds its geometry and no
     * mesh. Its mesh is built when the mod shows it.
     */
    boolean asleep;
    /** The section's part in a swap with the sections replacing it, one of the states of {@link LodSwap}. */
    byte swap;
    /** The section's place in the list of its swap state. */
    int swapIndex = -1;
    /** The frame the section began to linger. */
    int lingerSince;

    /** World block position of the section's minimum corner and its width in blocks. */
    public LodSection(int minX, int minY, int minZ, int width) {
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.width = width;
    }

    /** Whether a mesh of the section is in the scene, ground or water. */
    boolean hasMesh() {
        return instance != null || waterInstance != null;
    }

    public static boolean capturing() {
        return capturing;
    }

    /** Copies the mod's freshly built vertex buffers; any thread. */
    public void publishGeometry(List<ByteBuffer> opaque, List<ByteBuffer> withoutSsao,
                                List<ByteBuffer> transparent, int vertexBytes) {
        if (!capturing || closed) return;
        LodGeometry published = LodGeometry.copyOf(
                opaque, withoutSsao, transparent, vertexBytes);
        GEOMETRY_PUBLICATIONS.incrementAndGet();
        GEOMETRY_COPY_BYTES.addAndGet(published.bytes());
        LodGeometry replaced = pending.getAndSet(published);
        if (replaced != null) {
            PENDING_GEOMETRY_REPLACED.incrementAndGet();
            replaced.release();
        }
        markDirty();
    }

    public void publishEnabled(boolean enabled) {
        this.enabled = enabled;
        if (capturing) markDirty();
    }

    public void publishClosed() {
        closed = true;
        markDirty();
    }

    LodGeometry takePending() {
        return pending.getAndSet(null);
    }

    /** The next changed section, already eligible to be queued again. */
    static LodSection pollDirty() {
        LodSection section = DIRTY.poll();
        if (section != null) section.queued.set(false);
        return section;
    }

    static long drainGeometryPublications() {
        return GEOMETRY_PUBLICATIONS.getAndSet(0);
    }

    static long drainGeometryCopyBytes() {
        return GEOMETRY_COPY_BYTES.getAndSet(0);
    }

    static long drainPendingGeometryReplaced() {
        return PENDING_GEOMETRY_REPLACED.getAndSet(0);
    }

    private void markDirty() {
        if (queued.compareAndSet(false, true)) DIRTY.add(this);
    }
}
