/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod.dh;

/** Heap recommendation for running Distant Horizons terrain through Remix. */
public final class DistantHorizonsMemoryAdvice {
    public static final int RECOMMENDED_HEAP_MIB = 6 * 1024;
    private static final long MEBIBYTE = 1024L * 1024L;

    private DistantHorizonsMemoryAdvice() {
    }

    public static boolean shouldWarn(long maxHeapBytes) {
        return maxHeapBytes < RECOMMENDED_HEAP_MIB * MEBIBYTE;
    }

    public static long heapMiB(long maxHeapBytes) {
        return maxHeapBytes / MEBIBYTE;
    }
}
