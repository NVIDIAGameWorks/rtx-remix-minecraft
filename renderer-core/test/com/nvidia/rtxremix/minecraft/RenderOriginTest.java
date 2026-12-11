/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import com.nvidia.rtxremix.ErrorCode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RenderOriginTest {

    private static final Object WORLD = new Object();
    private static final Object OTHER_WORLD = new Object();

    /**
     * Records every move it is asked for, and accepts them while {@code accept} is true. A
     * refusal returns {@link ErrorCode#NOT_SUPPORTED}, as a runtime without a GPU-resident
     * scene does.
     */
    private static final class RecordingMover implements RenderOrigin.Mover {
        final List<double[]> moves = new ArrayList<>();
        boolean accept = true;

        @Override
        public int move(double x, double y, double z) {
            moves.add(new double[]{x, y, z});
            return accept ? ErrorCode.SUCCESS : ErrorCode.NOT_SUPPORTED;
        }
    }

    private static void assertOrigin(RenderOrigin origin, double x, double y, double z) {
        assertEquals(x, origin.x(), "origin x");
        assertEquals(y, origin.y(), "origin y");
        assertEquals(z, origin.z(), "origin z");
    }

    @Test
    void snapsToTheNearestGridMultiple() {
        assertEquals(0.0, RenderOrigin.snap(0.0));
        assertEquals(0.0, RenderOrigin.snap(255.9));
        assertEquals(512.0, RenderOrigin.snap(256.0));
        assertEquals(30208.0, RenderOrigin.snap(30000.0));
        assertEquals(-512.0, RenderOrigin.snap(-300.0));
        assertEquals(0.0, RenderOrigin.snap(-256.0));
        assertEquals(-30000128.0, RenderOrigin.snap(-29999984.0));
    }

    @Test
    void movesToTheCameraWhenAWorldIsFirstRendered() {
        RecordingMover mover = new RecordingMover();
        RenderOrigin origin = new RenderOrigin(mover, true);

        assertTrue(origin.update(WORLD, 30000.5, 70.0, -1200.25));
        assertOrigin(origin, 30208.0, 0.0, -1024.0);
        assertArrayEquals(new double[]{30208.0, 0.0, -1024.0}, mover.moves.get(0));

        assertTrue(origin.update(OTHER_WORLD, 100.0, 64.0, 100.0));
        assertOrigin(origin, 0.0, 0.0, 0.0);
        assertEquals(2, mover.moves.size());
    }

    @Test
    void aNewWorldAtTheSameGridPointMakesNoRuntimeCall() {
        RecordingMover mover = new RecordingMover();
        RenderOrigin origin = new RenderOrigin(mover, true);

        assertFalse(origin.update(WORLD, 10.0, 64.0, 10.0));
        assertTrue(mover.moves.isEmpty());
    }

    @Test
    void followsTheCameraOnceItIsMoreThanAGridStepAway() {
        RecordingMover mover = new RecordingMover();
        RenderOrigin origin = new RenderOrigin(mover, true);
        origin.update(WORLD, 0.0, 64.0, 0.0);

        assertFalse(origin.update(WORLD, 512.0, 64.0, -512.0));
        assertTrue(origin.update(WORLD, 512.5, 64.0, 0.0));
        assertOrigin(origin, 512.0, 0.0, 0.0);

        assertFalse(origin.update(WORLD, 100.0, 64.0, 0.0), "the way back stays within a step");
        assertTrue(origin.update(WORLD, -0.5, 64.0, 0.0));
        assertOrigin(origin, 0.0, 0.0, 0.0);
    }

    @Test
    void travelKeepsTheCameraWithinOneGridStepOfTheOrigin() {
        RecordingMover mover = new RecordingMover();
        RenderOrigin origin = new RenderOrigin(mover, true);
        for (int step = 0; step <= 200_000; step++) {
            double cameraX = step * 2.5;
            origin.update(WORLD, cameraX, 64.0, -cameraX);
            assertTrue(Math.abs(cameraX - origin.x()) <= RenderOrigin.GRID, "x stays within a step");
            assertTrue(Math.abs(-cameraX - origin.z()) <= RenderOrigin.GRID, "z stays within a step");
        }
        assertEquals(976, mover.moves.size(), "moves happen once per grid step travelled, not every frame");
    }

    @Test
    void aJumpMovesTheOriginToTheCamera() {
        RecordingMover mover = new RecordingMover();
        RenderOrigin origin = new RenderOrigin(mover, true);
        origin.update(WORLD, 8.5, 65.0, 8.5);

        assertTrue(origin.update(WORLD, 1000000.0, 80.0, -50000.0));
        assertOrigin(origin, 999936.0, 0.0, -50176.0);
        assertEquals(64.0f, origin.relativeX(1000000.0));
    }

    @Test
    void aRefusedMoveKeepsTheOriginForTheSession() {
        RecordingMover mover = new RecordingMover();
        RenderOrigin origin = new RenderOrigin(mover, true);
        origin.update(WORLD, 5000.0, 64.0, 5000.0);
        assertOrigin(origin, 5120.0, 0.0, 5120.0);

        mover.accept = false;
        assertFalse(origin.update(WORLD, 9000.0, 64.0, 5000.0));
        assertOrigin(origin, 5120.0, 0.0, 5120.0);

        mover.accept = true;
        assertFalse(origin.update(OTHER_WORLD, 0.0, 64.0, 0.0));
        assertOrigin(origin, 5120.0, 0.0, 5120.0);
        assertEquals(2, mover.moves.size());
    }

    @Test
    void resetMakesTheNextFrameStartFromTheCamera() {
        RecordingMover mover = new RecordingMover();
        RenderOrigin origin = new RenderOrigin(mover, true);
        origin.update(WORLD, 5000.0, 64.0, 5000.0);
        origin.reset();

        assertTrue(origin.update(WORLD, 300.0, 64.0, 0.0));
        assertOrigin(origin, 512.0, 0.0, 0.0);
    }

    @Test
    void relativeCoordinatesStayExactFarFromZero() {
        RenderOrigin origin = new RenderOrigin(new RecordingMover(), true);
        origin.update(WORLD, 29999000.0, 64.0, -29999000.0);
        assertOrigin(origin, 29999104.0, 0.0, -29999104.0);
        assertEquals(19.0625f, origin.relativeX(29999123.0625));
        assertEquals(-19.0625f, origin.relativeZ(-29999123.0625));
    }

    @Test
    void disabledOriginStaysAtZeroAndNeverCallsTheRuntime() {
        RecordingMover mover = new RecordingMover();
        RenderOrigin origin = new RenderOrigin(mover, false);

        assertFalse(origin.update(WORLD, 30000.0, 64.0, 30000.0));
        assertFalse(origin.update(WORLD, 1000000.0, 64.0, 0.0));
        assertOrigin(origin, 0.0, 0.0, 0.0);
        assertEquals(30000.0f, origin.relativeX(30000.0));
        assertTrue(mover.moves.isEmpty());
    }
}
