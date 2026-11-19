/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The point every position submitted to Remix is relative to.
 *
 * <p>Remix takes 32-bit floats, whose step is about 2 mm at 30,000 blocks from the
 * world's zero and 6 cm at a million. Positions stay in double precision until they
 * are submitted, and the origin is subtracted before the cast, so submitted values
 * stay small wherever the camera is.
 *
 * <p>The origin lies on a {@link #GRID}-block grid, so subtracting it from a block
 * coordinate is exact. It moves only when nothing it positioned survives the move:
 * when a world is first rendered, whose scene starts empty, and after the camera
 * jumps further than the view distance, which the renderer answers with a terrain
 * recapture. Everything else is resubmitted every frame or whenever its transform
 * changes.
 *
 * <p>Render thread only. Work prepared on another thread copies the coordinates it used.
 */
public final class RenderOrigin {

    private static final Logger LOGGER = LoggerFactory.getLogger(RenderOrigin.class);

    /** Spacing of the grid the origin lies on, in blocks. */
    public static final int GRID = 512;

    private static final boolean ENABLED =
            Boolean.parseBoolean(System.getProperty("rtxremix.renderOrigin", "true"));

    /** What an {@link #update} did to the origin. */
    public enum Move {
        /** The origin stayed where it was. */
        NONE,
        /** A world was rendered for the first time, and the origin was chosen for it. */
        NEW_WORLD,
        /** The camera jumped into another grid cell, and the origin followed it. */
        TELEPORT,
    }

    private final boolean enabled;
    private Object world;
    private double x;
    private double y;
    private double z;
    private double lastCameraX;
    private double lastCameraY;
    private double lastCameraZ;

    public RenderOrigin() {
        this(ENABLED);
    }

    /** With {@code enabled} false the origin stays at the world's zero. */
    RenderOrigin(boolean enabled) {
        this.enabled = enabled;
    }

    /**
     * Updates the origin for a frame, before anything of that frame is submitted.
     *
     * @param world the world being rendered, compared by identity
     * @param teleportDistance the camera movement in one frame, in blocks, that counts
     *        as a jump rather than travel
     * @return how the origin moved; on {@link Move#TELEPORT} the caller recaptures
     *         everything that holds a position relative to the old origin
     */
    public Move update(Object world, double cameraX, double cameraY, double cameraZ, double teleportDistance) {
        Move move = Move.NONE;
        if (world != this.world) {
            move = Move.NEW_WORLD;
        } else if (jumped(cameraX, cameraY, cameraZ, teleportDistance)
                && !inCell(cameraX, cameraY, cameraZ)) {
            move = Move.TELEPORT;
        }
        this.world = world;
        lastCameraX = cameraX;
        lastCameraY = cameraY;
        lastCameraZ = cameraZ;
        if (move != Move.NONE && enabled) {
            x = snap(cameraX);
            y = snap(cameraY);
            z = snap(cameraZ);
            LOGGER.info("Render origin set to ({}, {}, {}) after {}", (long) x, (long) y, (long) z, move);
        }
        return move;
    }

    /** Forgets the world, so the next one rendered chooses a new origin. */
    public void reset() {
        world = null;
    }

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public double z() {
        return z;
    }

    /** Returns a world X coordinate as it is submitted to Remix. */
    public float relativeX(double worldX) {
        return (float) (worldX - x);
    }

    /** Returns a world Y coordinate as it is submitted to Remix. */
    public float relativeY(double worldY) {
        return (float) (worldY - y);
    }

    /** Returns a world Z coordinate as it is submitted to Remix. */
    public float relativeZ(double worldZ) {
        return (float) (worldZ - z);
    }

    /** Returns the multiple of {@link #GRID} nearest to {@code coordinate}. */
    public static double snap(double coordinate) {
        return Math.floor(coordinate / GRID + 0.5) * GRID;
    }

    private boolean jumped(double cameraX, double cameraY, double cameraZ, double teleportDistance) {
        double dx = cameraX - lastCameraX;
        double dy = cameraY - lastCameraY;
        double dz = cameraZ - lastCameraZ;
        return dx * dx + dy * dy + dz * dz > teleportDistance * teleportDistance;
    }

    private boolean inCell(double cameraX, double cameraY, double cameraZ) {
        return !enabled
                || snap(cameraX) == x && snap(cameraY) == y && snap(cameraZ) == z;
    }
}
