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
                5);

        assertEquals(4, drawn);
        assertEquals(70.0, budget.radius());
    }

    /**
     * A radius that was briefly larger let more ground in, with room to spare. Kept, it held
     * the radius farther out than the same sections settle at from a fresh start.
     */
    @Test
    void theRadiusEndsAtTheFirstSectionPastWhatFitsWhateverIsDrawnBeyondIt() {
        LodBudget budget = new LodBudget(100);
        budget.evicted(200.0);

        int drawn = budget.settle(
                new double[] {10.0, 50.0, 60.0, 90.0, 120.0},
                new long[] {30, 30, 30, 4, 40},
                5);

        assertEquals(4, drawn);
        assertEquals(120.0, budget.radius());

        drawn = budget.settle(
                new double[] {10.0, 50.0, 60.0, 90.0, 120.0},
                new long[] {30, 30, 30, 6, 40},
                5);

        assertEquals(3, drawn);
        assertEquals(90.0, budget.radius());
    }

    @Test
    void theSameSectionsSettleAtTheSameDistanceWhateverTheRadiusWas() {
        double[] distances = {10.0, 20.0, 30.0};
        long[] bytes = {40, 40, 40};

        LodBudget pulledIn = new LodBudget(100);
        pulledIn.evicted(10.0);
        LodBudget leftOut = new LodBudget(100);
        leftOut.evicted(1000.0);

        assertEquals(2, pulledIn.settle(distances, bytes, 3));
        assertEquals(2, leftOut.settle(distances, bytes, 3));
        assertEquals(30.0, pulledIn.radius());
        assertEquals(30.0, leftOut.radius());
    }

    @Test
    void sectionsThatAllFitTheBudgetAreAllDrawn() {
        LodBudget budget = new LodBudget(100);
        budget.evicted(50.0);

        // Up to the whole budget, not the ceiling settling otherwise stops at.
        assertEquals(2, budget.settle(new double[] {10.0, 60.0}, new long[] {60, 40}, 2));
        assertEquals(UNLIMITED, budget.radius());

        budget.evicted(50.0);
        assertEquals(0, budget.settle(new double[0], new long[0], 0));
        assertEquals(UNLIMITED, budget.radius());
    }

    @Test
    void aSectionThatDoesNotFitHoldsTheRadiusAtItsDistance() {
        LodBudget budget = new LodBudget(100);
        budget.evicted(80.0);

        int drawn = budget.settle(
                new double[] {10.0, 40.0, 60.0},
                new long[] {90, 20, 5},
                3);

        assertEquals(1, drawn);
        // The nearest hole, even though a farther section would fit.
        assertEquals(40.0, budget.radius());
    }

    @Test
    void settlingLeavesAMarginBelowTheBudgetSoItDoesNotEvictAgainAtOnce() {
        LodBudget budget = new LodBudget(100);
        double[] distances = {10.0, 50.0, 90.0};

        assertEquals(1, budget.settle(distances, new long[] {90, 6, 10}, 3));
        assertEquals(50.0, budget.radius());
        assertEquals(2, budget.settle(distances, new long[] {90, 5, 10}, 3));
        assertEquals(90.0, budget.radius());
    }

    /** The radius admits a section only when it is strictly nearer, so a tie cannot be split. */
    @Test
    void sectionsAtOneDistanceAreDrawnTogetherOrNotAtAll() {
        LodBudget budget = new LodBudget(100);
        double[] distances = {10.0, 50.0, 50.0, 70.0};

        assertEquals(1, budget.settle(distances, new long[] {60, 20, 20, 5}, 4));
        assertEquals(50.0, budget.radius());

        assertEquals(3, budget.settle(distances, new long[] {60, 15, 15, 30}, 4));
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
