/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RenderOriginTest {

    private static final double VIEW_DISTANCE = 12 * 16;

    private static final Object WORLD = new Object();
    private static final Object OTHER_WORLD = new Object();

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
    void choosesTheOriginWhenAWorldIsFirstRendered() {
        RenderOrigin origin = new RenderOrigin(true);
        assertEquals(RenderOrigin.Move.NEW_WORLD, origin.update(WORLD, 30000.5, 70.0, -1200.25, VIEW_DISTANCE));
        assertOrigin(origin, 30208.0, 0.0, -1024.0);

        assertEquals(RenderOrigin.Move.NONE, origin.update(WORLD, 30001.0, 70.0, -1200.0, VIEW_DISTANCE));
        assertEquals(RenderOrigin.Move.NEW_WORLD, origin.update(OTHER_WORLD, 100.0, 64.0, 100.0, VIEW_DISTANCE));
        assertOrigin(origin, 0.0, 0.0, 0.0);
    }

    @Test
    void travelNeverMovesTheOrigin() {
        RenderOrigin origin = new RenderOrigin(true);
        origin.update(WORLD, 0.0, 64.0, 0.0, VIEW_DISTANCE);
        for (int step = 1; step <= 2000; step++) {
            assertEquals(RenderOrigin.Move.NONE, origin.update(WORLD, step * 2.0, 64.0, 0.0, VIEW_DISTANCE));
        }
        assertOrigin(origin, 0.0, 0.0, 0.0);
    }

    @Test
    void aJumpIntoAnotherCellMovesTheOrigin() {
        RenderOrigin origin = new RenderOrigin(true);
        origin.update(WORLD, 8.5, 65.0, 8.5, VIEW_DISTANCE);

        assertEquals(RenderOrigin.Move.TELEPORT, origin.update(WORLD, 1000000.0, 80.0, -50000.0, VIEW_DISTANCE));
        assertOrigin(origin, 999936.0, 0.0, -50176.0);
        assertEquals(64.0f, origin.relativeX(1000000.0));
    }

    @Test
    void aJumpWithinTheCellKeepsTheOrigin() {
        RenderOrigin origin = new RenderOrigin(true);
        origin.update(WORLD, -200.0, 64.0, 0.0, VIEW_DISTANCE);
        assertEquals(RenderOrigin.Move.NONE, origin.update(WORLD, 200.0, 64.0, 0.0, VIEW_DISTANCE));
        assertOrigin(origin, 0.0, 0.0, 0.0);
    }

    @Test
    void aShortMoveAcrossACellBoundaryKeepsTheOrigin() {
        RenderOrigin origin = new RenderOrigin(true);
        origin.update(WORLD, 250.0, 64.0, 0.0, VIEW_DISTANCE);
        assertEquals(RenderOrigin.Move.NONE, origin.update(WORLD, 400.0, 64.0, 0.0, VIEW_DISTANCE));
        assertOrigin(origin, 0.0, 0.0, 0.0);
    }

    @Test
    void resetMakesTheNextFrameChooseAgain() {
        RenderOrigin origin = new RenderOrigin(true);
        origin.update(WORLD, 5000.0, 64.0, 5000.0, VIEW_DISTANCE);
        origin.reset();
        assertEquals(RenderOrigin.Move.NEW_WORLD, origin.update(WORLD, 0.0, 64.0, 0.0, VIEW_DISTANCE));
        assertOrigin(origin, 0.0, 0.0, 0.0);
    }

    @Test
    void relativeCoordinatesStayExactFarFromZero() {
        RenderOrigin origin = new RenderOrigin(true);
        origin.update(WORLD, 29999000.0, 64.0, -29999000.0, VIEW_DISTANCE);
        assertOrigin(origin, 29999104.0, 0.0, -29999104.0);
        assertEquals(19.0625f, origin.relativeX(29999123.0625));
        assertEquals(-19.0625f, origin.relativeZ(-29999123.0625));
    }

    @Test
    void disabledOriginStaysAtZero() {
        RenderOrigin origin = new RenderOrigin(false);
        origin.update(WORLD, 30000.0, 64.0, 30000.0, VIEW_DISTANCE);
        assertEquals(RenderOrigin.Move.NONE, origin.update(WORLD, 1000000.0, 64.0, 0.0, VIEW_DISTANCE));
        assertOrigin(origin, 0.0, 0.0, 0.0);
        assertEquals(30000.0f, origin.relativeX(30000.0));
    }
}
