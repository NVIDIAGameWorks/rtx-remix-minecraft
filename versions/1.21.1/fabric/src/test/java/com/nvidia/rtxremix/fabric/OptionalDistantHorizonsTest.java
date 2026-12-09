/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric;

import com.nvidia.rtxremix.minecraft.lod.LodTerrain;
import com.nvidia.rtxremix.minecraft.profiling.PerformanceTimer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Runs under Fabric Loader without Distant Horizons on the runtime class path. */
@Tag("fabric")
class OptionalDistantHorizonsTest {

    @Test
    void inactiveIntegrationDoesNotResolveDistantHorizonsClasses() {
        LodTerrain terrain = new LodTerrain(new PerformanceTimer());
        try {
            terrain.update(null, 0, 0, null, false, null);
        } finally {
            terrain.destroy();
        }
    }
}
