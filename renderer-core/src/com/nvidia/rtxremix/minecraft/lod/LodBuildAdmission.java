/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bounds Distant Horizons render-data generation before it begins. A denied start follows DH's
 * ordinary retry path, so selection order, hidden parents, and eventual terrain coverage remain
 * its responsibility.
 */
public final class LodBuildAdmission {

    private static final int MAX_STARTS_PER_FRAME =
            positiveOrUnlimited(Integer.getInteger("rtxremix.lod.dh.maxStartsPerFrame", 2));
    private static final int MAX_IN_FLIGHT =
            positiveOrUnlimited(Integer.getInteger("rtxremix.lod.dh.maxBuildsInFlight", 6));

    private static final AtomicInteger startsRemaining = new AtomicInteger();
    private static final AtomicInteger inFlight = new AtomicInteger();
    private static final AtomicLong admitted = new AtomicLong();
    private static final AtomicLong denied = new AtomicLong();

    private LodBuildAdmission() {}

    /** Replenishes the start budget once per captured frame. Render thread only. */
    public static void beginFrame(boolean capturing) {
        startsRemaining.set(capturing ? MAX_STARTS_PER_FRAME : 0);
    }

    /** Called at the head of DH's retryable section-upload entry point. Any thread. */
    public static boolean tryAcquire() {
        if (!takeStart()) {
            denied.incrementAndGet();
            return false;
        }
        while (true) {
            int current = inFlight.get();
            if (current >= MAX_IN_FLIGHT) {
                restoreStart();
                denied.incrementAndGet();
                return false;
            }
            if (inFlight.compareAndSet(current, current + 1)) {
                admitted.incrementAndGet();
                return true;
            }
        }
    }

    /** Completes one start admitted by {@link #tryAcquire()}. Any thread. */
    public static void release() {
        int remaining = inFlight.decrementAndGet();
        if (remaining < 0) {
            inFlight.incrementAndGet();
            throw new IllegalStateException("LOD build admission released more than once");
        }
    }

    public static long drainAdmitted() {
        return admitted.getAndSet(0);
    }

    public static long drainDenied() {
        return denied.getAndSet(0);
    }

    public static int inFlight() {
        return inFlight.get();
    }

    private static boolean takeStart() {
        while (true) {
            int current = startsRemaining.get();
            if (current == 0) return false;
            if (startsRemaining.compareAndSet(current, current - 1)) return true;
        }
    }

    private static void restoreStart() {
        while (true) {
            int current = startsRemaining.get();
            if (current >= MAX_STARTS_PER_FRAME
                    || startsRemaining.compareAndSet(current, current + 1)) return;
        }
    }

    private static int positiveOrUnlimited(int value) {
        return value > 0 ? value : Integer.MAX_VALUE;
    }
}
