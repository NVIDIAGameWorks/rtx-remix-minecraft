/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod;

/**
 * How far LOD terrain is drawn when an LOD mod's range outruns the mesh budget: the bytes
 * installed, and the distance of the nearest section the budget has left undrawn.
 *
 * <p>An eviction pulls the radius in, and it must come back out. Sections arrive in the mod's
 * order, not nearest first, so the eviction that makes room for a near one gives up more than
 * the settled terrain needs; every resource reload and every change of the mod's settings sends
 * all of them again. A radius that only shrank crept toward the camera for as long as the game
 * ran. {@link #settle} draws the sections that fit, nearest first, and no others.</p>
 *
 * <p>Render thread only.</p>
 */
public final class LodBudget {

    private long max;
    private long installed;
    private double radius = Double.POSITIVE_INFINITY;

    public LodBudget(long maxBytes) {
        max = maxBytes;
    }

    public long max() {
        return max;
    }

    public void setMax(long maxBytes) {
        max = maxBytes;
    }

    public long installed() {
        return installed;
    }

    public void added(long bytes) {
        installed += bytes;
    }

    public void removed(long bytes) {
        installed -= bytes;
    }

    /** Forgets the radius and what is installed, when every mesh has been dropped. */
    public void reset() {
        installed = 0;
        radius = Double.POSITIVE_INFINITY;
    }

    /** Lifts the radius while the meshes are rebuilt and their sections drawn afresh. */
    public void liftRadius() {
        radius = Double.POSITIVE_INFINITY;
    }

    /** Blocks from the camera past which no section is drawn; infinite while everything fits. */
    public double radius() {
        return radius;
    }

    /** Whether a section this far from the camera is drawn. */
    public boolean draws(double distance) {
        return distance < radius;
    }

    public boolean fits(long bytes) {
        return installed + bytes <= max;
    }

    /**
     * What making room evicts down to: a tenth of the budget stays free, so the next near
     * section does not evict again.
     */
    public long evictionTarget() {
        return max - max / 10;
    }

    /** A section this far away was left undrawn for want of room. */
    public void evicted(double distance) {
        radius = Math.min(radius, distance);
    }

    /**
     * Settles which sections the budget draws: all of them when they fit, and otherwise as
     * many as fit, nearest first, counting every section's mesh whether it is drawn now or
     * starved. The radius moves to the first section past them, or lifts when there is none.
     * The caller builds again the starved ones among the sections returned and gives up the
     * drawn ones past them.
     *
     * <p>The answer depends on the sections alone, not on which of them happen to be drawn,
     * so the radius is the same whatever order they arrived in. Ground left drawn past what
     * fits is given up rather than kept while it has room: a radius that was briefly larger
     * installed more of it, and the radius then settled farther out than after a start with
     * the same sections. The radius admits a section only when it is strictly nearer, so
     * sections at one distance are drawn together or not at all. Settling stops a twentieth
     * short of the budget, half of what an eviction frees, so the two do not chase each
     * other.</p>
     *
     * @param distances each section's distance, nearest first, drawn and starved alike
     * @param bytes each one's mesh size: installed, last built, or estimated
     * @param count how many entries of the arrays are in use
     * @return how many sections, from the nearest, the budget draws
     */
    public int settle(double[] distances, long[] bytes, int count) {
        long all = 0;
        for (int i = 0; i < count; i++) all += bytes[i];
        int drawn = count;
        if (all > max) {
            long ceiling = max - max / 20;
            long total = 0;
            drawn = 0;
            while (drawn < count) {
                // One group of sections at the same distance.
                int end = drawn;
                long group = 0;
                while (end < count && distances[end] == distances[drawn]) group += bytes[end++];
                if (total + group > ceiling) break;
                total += group;
                drawn = end;
            }
        }
        radius = drawn < count ? distances[drawn] : Double.POSITIVE_INFINITY;
        return drawn;
    }
}
