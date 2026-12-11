/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import com.nvidia.rtxremix.ErrorCode;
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
 * coordinate is exact. It follows the camera once the camera is more than one grid
 * step away on any axis. Each move goes through the runtime's {@code SetWorldOrigin},
 * which moves the retained instances, lights and history submitted before it, so
 * nothing is resubmitted. A move must therefore happen before anything of the frame
 * is submitted. If the runtime refuses a move, the origin stays where it is for the
 * rest of the session.
 *
 * <p>Render thread only. Work prepared on another thread copies the coordinates it used.
 */
public final class RenderOrigin {

    private static final Logger LOGGER = LoggerFactory.getLogger(RenderOrigin.class);

    /** Spacing of the grid the origin lies on, in blocks. */
    public static final int GRID = 512;

    private static final boolean ENABLED =
            Boolean.parseBoolean(System.getProperty("rtxremix.renderOrigin", "true"));

    /** Moves the runtime's world origin. */
    @FunctionalInterface
    public interface Mover {
        /**
         * Moves the runtime's world origin to the given coordinates and returns the Remix
         * {@link ErrorCode}: {@link ErrorCode#SUCCESS}, or why the runtime refused. The caller
         * logs a refusal, so the mover does not.
         */
        int move(double x, double y, double z);
    }

    private final Mover mover;
    private boolean enabled;
    private Object world;
    private double x;
    private double y;
    private double z;

    public RenderOrigin(Mover mover) {
        this(mover, ENABLED);
    }

    /** With {@code enabled} false the origin stays at the world's zero. */
    RenderOrigin(Mover mover, boolean enabled) {
        this.mover = mover;
        this.enabled = enabled;
    }

    /**
     * Moves the origin to the camera's grid point when a world is first rendered or the
     * camera has left the origin's neighbourhood. Call before anything of the frame is
     * submitted.
     *
     * @param world the world being rendered, compared by identity
     * @return whether the origin moved
     */
    public boolean update(Object world, double cameraX, double cameraY, double cameraZ) {
        boolean newWorld = world != this.world;
        this.world = world;
        if (!enabled || !newWorld && near(cameraX, cameraY, cameraZ)) {
            return false;
        }
        double newX = snap(cameraX);
        double newY = snap(cameraY);
        double newZ = snap(cameraZ);
        if (newX == x && newY == y && newZ == z) {
            return false;
        }
        int result = mover.move(newX, newY, newZ);
        if (result != ErrorCode.SUCCESS) {
            LOGGER.error("Remix refused to move the world origin to ({}, {}, {}): {}; "
                            + "positions stay relative to ({}, {}, {}) for the rest of the session",
                    (long) newX, (long) newY, (long) newZ, ErrorCode.toString(result),
                    (long) x, (long) y, (long) z);
            enabled = false;
            return false;
        }
        x = newX;
        y = newY;
        z = newZ;
        LOGGER.info("Render origin moved to ({}, {}, {})", (long) x, (long) y, (long) z);
        return true;
    }

    /** Forgets the world, so the next one rendered places the origin at its camera. */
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

    private boolean near(double cameraX, double cameraY, double cameraZ) {
        return Math.abs(cameraX - x) <= GRID
                && Math.abs(cameraY - y) <= GRID
                && Math.abs(cameraZ - z) <= GRID;
    }
}
