/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LodBudgetTest {

    private static final double UNLIMITED = Double.POSITIVE_INFINITY;
    private static final boolean DRAWN = false;
    private static final boolean STARVED = true;

    @Test
    void anUnfilledBudgetDrawsToAnyDistance() {
        LodBudget budget = new LodBudget(100);
        budget.added(60);

        assertEquals(UNLIMITED, budget.radius());
        assertTrue(budget.draws(1.0e9));
        assertTrue(budget.fits(40));
        assertFalse(budget.fits(41));
    }

    @Test
    void anEvictionPullsTheRadiusInToTheNearestSectionGivenUp() {
        LodBudget budget = new LodBudget(100);
        budget.evicted(70.0);
        budget.evicted(50.0);
        budget.evicted(60.0);

        assertEquals(50.0, budget.radius());
        assertTrue(budget.draws(49.9));
        assertFalse(budget.draws(50.0));
    }

    /**
     * Sections arriving far ones first overflow the budget before the near ones are in, and the
     * eviction that makes room leaves a tenth of the budget free. That room is drawn again.
     */
    @Test
    void aRadiusCutByAnEvictionGrowsBackToWhatFits() {
        LodBudget budget = new LodBudget(100);
        budget.evicted(50.0);

        int drawn = budget.settle(
                new double[] {10.0, 20.0, 50.0, 60.0, 70.0},
                new long[] {30, 30, 10, 10, 30},
                new boolean[] {DRAWN, DRAWN, STARVED, STARVED, STARVED},
                5);

        assertEquals(4, drawn);
        assertEquals(70.0, budget.radius());
    }

    /**
     * Ground left drawn past the radius, from the order the sections arrived in, is given up
     * when nearer ground needs its room, so it does not hold the radius in.
     */
    @Test
    void groundDrawnPastTheRadiusDoesNotCountAgainstNearerGround() {
        LodBudget budget = new LodBudget(100);
        budget.evicted(50.0);

        int drawn = budget.settle(
                new double[] {10.0, 50.0, 60.0, 90.0},
                new long[] {30, 30, 30, 40},
                new boolean[] {DRAWN, STARVED, STARVED, DRAWN},
                4);

        assertEquals(3, drawn);
    }

    @Test
    void theSameSectionsSettleAtTheSameDistanceWhicheverWereDrawnFirst() {
        double[] distances = {10.0, 20.0, 30.0};
        long[] bytes = {40, 40, 40};

        LodBudget nearFirst = new LodBudget(100);
        nearFirst.evicted(30.0);
        int nearDrawn = nearFirst.settle(distances, bytes, new boolean[] {DRAWN, DRAWN, STARVED}, 3);

        LodBudget farFirst = new LodBudget(100);
        farFirst.evicted(10.0);
        int farDrawn = farFirst.settle(distances, bytes, new boolean[] {STARVED, DRAWN, DRAWN}, 3);

        assertEquals(2, nearDrawn);
        assertEquals(2, farDrawn);
        assertEquals(30.0, nearFirst.radius());
    }

    @Test
    void nothingLeftStarvedLiftsTheRadius() {
        LodBudget budget = new LodBudget(100);
        budget.evicted(50.0);

        assertEquals(1, budget.settle(new double[] {10.0}, new long[] {60}, new boolean[] {DRAWN}, 1));
        assertEquals(UNLIMITED, budget.radius());

        budget.evicted(50.0);
        assertEquals(0, budget.settle(new double[0], new long[0], new boolean[0], 0));
        assertEquals(UNLIMITED, budget.radius());
    }

    @Test
    void aSectionThatDoesNotFitHoldsTheRadiusAtItsDistance() {
        LodBudget budget = new LodBudget(100);
        budget.evicted(80.0);

        int drawn = budget.settle(
                new double[] {10.0, 40.0, 60.0},
                new long[] {90, 20, 5},
                new boolean[] {DRAWN, STARVED, STARVED},
                3);

        assertEquals(1, drawn);
        // The nearest hole, even though a farther section would fit.
        assertEquals(40.0, budget.radius());
    }

    @Test
    void settlingLeavesAMarginBelowTheBudgetSoItDoesNotEvictAgainAtOnce() {
        LodBudget budget = new LodBudget(100);
        double[] distances = {10.0, 50.0};
        boolean[] starved = {DRAWN, STARVED};

        assertEquals(1, budget.settle(distances, new long[] {90, 6}, starved, 2));
        assertEquals(50.0, budget.radius());
        assertEquals(2, budget.settle(distances, new long[] {90, 5}, starved, 2));
        assertEquals(UNLIMITED, budget.radius());
    }

    /** The radius admits a section only when it is strictly nearer, so a tie cannot be split. */
    @Test
    void sectionsAtOneDistanceAreDrawnTogetherOrNotAtAll() {
        LodBudget budget = new LodBudget(100);
        double[] distances = {10.0, 50.0, 50.0, 70.0};
        boolean[] starved = {DRAWN, STARVED, STARVED, STARVED};

        assertEquals(1, budget.settle(distances, new long[] {60, 20, 20, 5}, starved, 4));
        assertEquals(50.0, budget.radius());

        assertEquals(3, budget.settle(distances, new long[] {60, 15, 15, 30}, starved, 4));
        assertEquals(70.0, budget.radius());
    }

    @Test
    void resettingForgetsTheRadiusAndTheInstalledBytes() {
        LodBudget budget = new LodBudget(100);
        budget.added(80);
        budget.evicted(50.0);

        budget.reset();

        assertEquals(UNLIMITED, budget.radius());
        assertEquals(0, budget.installed());
    }
}
