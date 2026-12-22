/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

/**
 * The clock behind the vanilla beacon beam's spin.
 *
 * <p>Vanilla turns the beam's core from a clock that wraps every
 * {@link #VANILLA_PERIOD_TICKS} ticks, a quarter turn. A square beam looks the
 * same a quarter turn on, so vanilla never shows the wrap. Remix does: the
 * angle is part of the core's instance transform, the runtime derives motion
 * vectors from one frame's transform to the next, and a quarter turn in one
 * frame is a motion across the whole core, which frame generation follows into
 * a torn frame. Over {@link #PERIOD_TICKS} the core makes a whole turn, so the
 * transform after the wrap is the one before it.
 */
public final class BeaconBeamSpin {

    /** {@code BeaconRenderer.renderBeaconBeam}'s own period. */
    static final int VANILLA_PERIOD_TICKS = 40;

    /**
     * The period the beam's clock wraps at instead: the fewest whole vanilla
     * periods that make whole turns. Whole vanilla periods leave the texture
     * scroll, which repeats within one, as it was.
     */
    public static final int PERIOD_TICKS = 4 * VANILLA_PERIOD_TICKS;

    private BeaconBeamSpin() {}

    /** Vanilla's rotation of the core about its axis at a clock value, in degrees. */
    static float degrees(float clock) {
        return clock * 2.25f - 45.0f;
    }
}
