/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BeaconBeamSpinTest {

    @Test
    void theBeamIsBackWhereItStartedWhenItsClockWraps() {
        float turned = BeaconBeamSpin.degrees(BeaconBeamSpin.PERIOD_TICKS) - BeaconBeamSpin.degrees(0.0f);
        assertEquals(0.0f, turned % 360.0f, "the wrap must be whole turns, or the beam jumps");
    }

    @Test
    void thePeriodIsWholeVanillaPeriods() {
        // Vanilla's texture scroll repeats within its own period, so whole
        // vanilla periods leave the scroll as it was.
        assertEquals(0, BeaconBeamSpin.PERIOD_TICKS % BeaconBeamSpin.VANILLA_PERIOD_TICKS);
    }
}
