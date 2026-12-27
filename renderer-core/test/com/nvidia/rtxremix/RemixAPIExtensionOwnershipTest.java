/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RemixAPIExtensionOwnershipTest {

    private static final class CountingRemixAPI extends RemixAPI {
        private long nextHandle = 100L;
        private final Map<Long, Long> nextPtr = new HashMap<>();
        private final Map<Long, Integer> freeCounts = new HashMap<>();
        long lastDrawPNext = -1L;

        CountingRemixAPI() {
            super(true);
        }

        long allocNode(long chainNext) {
            long handle = nextHandle++;
            nextPtr.put(handle, chainNext);
            freeCounts.put(handle, 0);
            return handle;
        }

        int freeCount(long handle) {
            return freeCounts.getOrDefault(handle, 0);
        }

        @Override
        long allocBoneTransformsExt(ByteBuffer transforms, int count, long chainNext) {
            return allocNode(chainNext);
        }

        @Override
        long allocGpuInstancingExt(ByteBuffer transforms, int count, long chainNext) {
            return allocNode(chainNext);
        }

        @Override
        long allocBlendExt(InstanceInfoBlendEXT blendExt, long chainNext) {
            long handle = allocNode(chainNext);
            blendExt.nativePtr = handle;
            return handle;
        }

        @Override
        void freeExt(long extPtr) {
            long cur = extPtr;
            while (cur != 0) {
                int count = freeCounts.getOrDefault(cur, 0) + 1;
                freeCounts.put(cur, count);
                cur = nextPtr.getOrDefault(cur, 0L);
            }
        }

        @Override
        void freeSingleExt(long extPtr) {
            if (extPtr != 0) {
                freeCounts.put(extPtr, freeCounts.getOrDefault(extPtr, 0) + 1);
            }
        }

        @Override
        public void drawInstance(long meshHandle, float[] transform,
                                 int categoryFlags, int doubleSided, long pNext) {
            lastDrawPNext = pNext;
        }
    }

    @Test
    void drawInstanceFreesCombinedBlendInstancingAndBoneExactlyOnce() {
        CountingRemixAPI api = new CountingRemixAPI();
        InstanceInfo info = new InstanceInfo();
        info.mesh = 1L;
        info.boneTransformsExt = new InstanceInfoBoneTransformsEXT();
        info.boneTransformsExt.transformData = ByteBuffer.allocateDirect(48);
        info.boneTransformsExt.count = 1;
        info.gpuInstancingExt = new InstanceInfoGpuInstancingEXT();
        info.gpuInstancingExt.transformData = ByteBuffer.allocateDirect(48);
        info.gpuInstancingExt.count = 1;
        info.blendExt = new InstanceInfoBlendEXT();

        api.drawInstance(info);

        assertEquals(3, api.freeCounts.size());
        for (Map.Entry<Long, Integer> entry : api.freeCounts.entrySet()) {
            assertEquals(1, entry.getValue(),
                    "Extension node " + entry.getKey() + " should be freed exactly once");
        }
        assertEquals(0L, info.blendExt.nativePtr,
                "blendExt.nativePtr must be cleared after drawInstance frees it");
        // Calling freeNative() afterwards must be a safe no-op.
        info.blendExt.freeNative();
    }

    @Test
    void drawInstanceFreesTwoExtensionPairsExactlyOnce() {
        // Blend + instancing
        CountingRemixAPI api1 = new CountingRemixAPI();
        InstanceInfo info1 = new InstanceInfo();
        info1.mesh = 1L;
        info1.gpuInstancingExt = new InstanceInfoGpuInstancingEXT();
        info1.gpuInstancingExt.transformData = ByteBuffer.allocateDirect(48);
        info1.gpuInstancingExt.count = 1;
        info1.blendExt = new InstanceInfoBlendEXT();
        api1.drawInstance(info1);
        assertEquals(2, api1.freeCounts.size());
        api1.freeCounts.values().forEach(c -> assertEquals(1, c));
        assertEquals(0L, info1.blendExt.nativePtr);

        // Blend + bone
        CountingRemixAPI api2 = new CountingRemixAPI();
        InstanceInfo info2 = new InstanceInfo();
        info2.mesh = 1L;
        info2.boneTransformsExt = new InstanceInfoBoneTransformsEXT();
        info2.boneTransformsExt.transformData = ByteBuffer.allocateDirect(48);
        info2.boneTransformsExt.count = 1;
        info2.blendExt = new InstanceInfoBlendEXT();
        api2.drawInstance(info2);
        assertEquals(2, api2.freeCounts.size());
        api2.freeCounts.values().forEach(c -> assertEquals(1, c));
        assertEquals(0L, info2.blendExt.nativePtr);

        // Instancing + bone
        CountingRemixAPI api3 = new CountingRemixAPI();
        InstanceInfo info3 = new InstanceInfo();
        info3.mesh = 1L;
        info3.boneTransformsExt = new InstanceInfoBoneTransformsEXT();
        info3.boneTransformsExt.transformData = ByteBuffer.allocateDirect(48);
        info3.boneTransformsExt.count = 1;
        info3.gpuInstancingExt = new InstanceInfoGpuInstancingEXT();
        info3.gpuInstancingExt.transformData = ByteBuffer.allocateDirect(48);
        info3.gpuInstancingExt.count = 1;
        api3.drawInstance(info3);
        assertEquals(2, api3.freeCounts.size());
        api3.freeCounts.values().forEach(c -> assertEquals(1, c));
    }

    @Test
    void drawInstanceWithNoExtensionsDoesNotFreeAnything() {
        CountingRemixAPI api = new CountingRemixAPI();
        InstanceInfo info = new InstanceInfo();
        info.mesh = 1L;

        api.drawInstance(info);

        assertEquals(0L, api.lastDrawPNext);
        assertTrue(api.freeCounts.isEmpty());
    }

    @Test
    void drawInstancedPreservesCallerOwnedPNextChain() {
        CountingRemixAPI api = new CountingRemixAPI();
        long callerTail = api.allocNode(0L);
        long callerHead = api.allocNode(callerTail);

        ByteBuffer transforms = ByteBuffer.allocateDirect(48);
        api.drawInstanced(1L, transforms, 1, 0, 0, callerHead);

        long gpuNode = api.lastDrawPNext;
        assertEquals(1, api.freeCount(gpuNode),
                "Temporary GPU instancing node must be freed once");
        assertEquals(0, api.freeCount(callerHead),
                "Caller-owned pNext head must not be freed by drawInstanced");
        assertEquals(0, api.freeCount(callerTail),
                "Caller-owned pNext tail must not be freed by drawInstanced");
    }

    @Test
    void drawInstancedWithNullPNextFreesTemporaryNodeOnce() {
        CountingRemixAPI api = new CountingRemixAPI();
        ByteBuffer transforms = ByteBuffer.allocateDirect(48);

        api.drawInstanced(1L, transforms, 1, 0, 0, 0L);

        assertEquals(1, api.freeCounts.size());
        assertEquals(1, api.freeCount(api.lastDrawPNext));
    }
}
