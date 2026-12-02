/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LodSwapTest {

    private static LodSection section(boolean enabled, boolean installed, boolean shown, byte swap) {
        LodSection section = new LodSection(0, 0, 0, 64);
        section.enabled = enabled;
        section.installed = installed;
        section.shown = shown;
        section.swap = swap;
        return section;
    }

    /**
     * The mod keeps the coarser parents of every section it draws loaded and hidden. Each held
     * a mesh, and together they took over a third of the mesh budget from the ground in view.
     */
    @Test
    void aSectionTheModHidesThatIsNotDrawnGoesToSleep() {
        assertEquals(LodSwap.Step.SLEEP, LodSwap.onVisibility(section(false, false, false, LodSwap.NONE)));
        assertEquals(LodSwap.Step.SLEEP, LodSwap.onVisibility(section(false, true, false, LodSwap.NONE)));
    }

    @Test
    void aSectionHeldHiddenGoesToSleepWhenTheModHidesIt() {
        assertEquals(LodSwap.Step.SLEEP, LodSwap.onVisibility(section(false, true, false, LodSwap.HELD)));
    }

    /** What replaces it is built after the mod hides it, so it stays drawn until then. */
    @Test
    void aSectionTheModHidesWhileItIsDrawnLingers() {
        assertEquals(LodSwap.Step.LINGER, LodSwap.onVisibility(section(false, true, true, LodSwap.NONE)));
    }

    @Test
    void aSectionTheModShowsWithoutAMeshIsAwaited() {
        assertEquals(LodSwap.Step.AWAIT, LodSwap.onVisibility(section(true, false, false, LodSwap.NONE)));
    }

    @Test
    void aSectionTheModShowsAgainWhileItLingersIsKept() {
        assertEquals(LodSwap.Step.KEEP, LodSwap.onVisibility(section(true, true, true, LodSwap.LINGERING)));
    }

    @Test
    void aSectionTheModShowsWithItsMeshInstalledIsShown() {
        assertEquals(LodSwap.Step.SHOW, LodSwap.onVisibility(section(true, true, false, LodSwap.NONE)));
    }
}
