/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LodBuildAdmissionTest {

    private int acquired;

    @AfterEach
    void releaseAdmissions() {
        while (acquired-- > 0) LodBuildAdmission.release();
        acquired = 0;
        LodBuildAdmission.beginFrame(false);
        LodBuildAdmission.drainAdmitted();
        LodBuildAdmission.drainDenied();
    }

    @Test
    void boundsStartsWithinOneFrame() {
        LodBuildAdmission.beginFrame(true);

        assertTrue(acquire());
        assertTrue(acquire());
        assertFalse(LodBuildAdmission.tryAcquire());
    }

    @Test
    void retriesCanStartAfterTheNextFrame() {
        LodBuildAdmission.beginFrame(true);
        assertTrue(acquire());
        assertTrue(acquire());
        assertFalse(LodBuildAdmission.tryAcquire());

        LodBuildAdmission.beginFrame(true);
        assertTrue(acquire());
    }

    @Test
    void boundsWorkThatHasNotCompletedAcrossFrames() {
        for (int frame = 0; frame < 3; frame++) {
            LodBuildAdmission.beginFrame(true);
            assertTrue(acquire());
            assertTrue(acquire());
        }

        LodBuildAdmission.beginFrame(true);
        assertFalse(LodBuildAdmission.tryAcquire());
        LodBuildAdmission.release();
        acquired--;
        assertTrue(acquire());
    }

    private boolean acquire() {
        boolean admitted = LodBuildAdmission.tryAcquire();
        if (admitted) acquired++;
        return admitted;
    }
}
