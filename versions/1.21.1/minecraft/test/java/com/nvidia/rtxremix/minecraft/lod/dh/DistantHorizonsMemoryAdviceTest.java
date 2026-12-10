/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod.dh;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DistantHorizonsMemoryAdviceTest {
    private static final long MEBIBYTE = 1024L * 1024L;

    @Test
    void warnsBelowSixGiB() {
        assertTrue(DistantHorizonsMemoryAdvice.shouldWarn(6143L * MEBIBYTE));
        assertFalse(DistantHorizonsMemoryAdvice.shouldWarn(6144L * MEBIBYTE));
        assertFalse(DistantHorizonsMemoryAdvice.shouldWarn(8192L * MEBIBYTE));
    }

    @Test
    void reportsTheLauncherFriendlyAllocatedMemoryValue() {
        assertEquals(4096, DistantHorizonsMemoryAdvice.heapMiB(4096L * MEBIBYTE));
    }
}
