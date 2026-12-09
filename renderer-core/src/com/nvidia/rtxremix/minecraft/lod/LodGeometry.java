/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod;

import com.nvidia.rtxremix.minecraft.util.DirectBufferPool;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One copy of an LOD section's vertex buffers in the LOD mod's own quad format.
 * The section keeps a reference so a clip change or a material reload can
 * rebuild its Remix mesh without asking the LOD mod again, and each in-flight
 * build holds another; the last release returns the buffer.
 */
final class LodGeometry {

    enum Lane {
        OPAQUE,
        WITHOUT_SSAO,
        TRANSPARENT
    }

    final ByteBuffer data;
    final int vertexBytes;
    final int quadBytes;
    final int quadCount;
    private final int opaqueEnd;
    private final int withoutSsaoEnd;
    private final AtomicInteger refs = new AtomicInteger(1);
    private volatile int[] waterQuads;
    private volatile short[] materialTileIds;

    private LodGeometry(ByteBuffer data, int vertexBytes, int opaqueEnd,
                        int withoutSsaoEnd, int quadCount) {
        this.data = data;
        this.vertexBytes = vertexBytes;
        this.quadBytes = vertexBytes * 4;
        this.opaqueEnd = opaqueEnd;
        this.withoutSsaoEnd = withoutSsaoEnd;
        this.quadCount = quadCount;
    }

    /** Copies the buffers' remaining bytes; the caller keeps ownership of them. */
    static LodGeometry copyOf(List<ByteBuffer> opaque, List<ByteBuffer> transparent) {
        return copyOf(opaque, List.of(), transparent, LodMeshBuilder.DH_VERTEX_BYTES);
    }

    /** Copies every DH terrain lane in draw order; the caller keeps ownership of them. */
    static LodGeometry copyOf(List<ByteBuffer> opaque, List<ByteBuffer> withoutSsao,
                              List<ByteBuffer> transparent, int vertexBytes) {
        if (vertexBytes != 16 && vertexBytes != 24) {
            throw new IllegalArgumentException("Unsupported DH terrain vertex size: " + vertexBytes);
        }
        int quadBytes = vertexBytes * 4;
        int opaqueBytes = remaining(opaque, quadBytes);
        int withoutSsaoBytes = remaining(withoutSsao, quadBytes);
        int transparentBytes = remaining(transparent, quadBytes);
        int bytes = opaqueBytes + withoutSsaoBytes + transparentBytes;
        ByteBuffer data = DirectBufferPool.acquire(Math.max(bytes, 1));
        put(data, opaque, quadBytes);
        put(data, withoutSsao, quadBytes);
        put(data, transparent, quadBytes);
        data.flip();
        int opaqueEnd = opaqueBytes / quadBytes;
        int withoutSsaoEnd = opaqueEnd + withoutSsaoBytes / quadBytes;
        return new LodGeometry(data, vertexBytes, opaqueEnd, withoutSsaoEnd, bytes / quadBytes);
    }

    Lane lane(int quad) {
        if (quad < opaqueEnd) return Lane.OPAQUE;
        if (quad < withoutSsaoEnd) return Lane.WITHOUT_SSAO;
        return Lane.TRANSPARENT;
    }

    long bytes() {
        return data.remaining();
    }

    /**
     * The quads of water, by index, found on first use, so a section's water can be built
     * without reading its ground. Any thread holding a reference.
     */
    int[] waterQuads() {
        int[] quads = waterQuads;
        if (quads != null) return quads;
        int count = 0;
        for (int quad = 0; quad < quadCount; quad++) {
            if (isWater(quad)) count++;
        }
        quads = new int[count];
        for (int quad = 0, next = 0; next < count; quad++) {
            if (isWater(quad)) quads[next++] = quad;
        }
        waterQuads = quads;
        return quads;
    }

    /** Whether every tile this geometry references has a render-thread-created material. */
    boolean materialsReady(LodMaterialResolver materials) {
        short[] tileIds = materialTileIds;
        if (tileIds == null) {
            tileIds = new short[quadCount];
            for (int quad = 0; quad < quadCount; quad++) {
                tileIds[quad] = data.getShort(quad * quadBytes + 14);
            }
            materialTileIds = tileIds;
        }
        for (short tileId : tileIds) {
            if (!materials.hasMaterial(tileId & 0xFFFF)) return false;
        }
        return true;
    }

    private boolean isWater(int quad) {
        return data.get(quad * quadBytes + LodMeshBuilder.MATERIAL_OFFSET)
                == LodMeshBuilder.WATER_MATERIAL;
    }

    void retain() {
        refs.incrementAndGet();
    }

    void release() {
        int left = refs.decrementAndGet();
        if (left == 0) {
            DirectBufferPool.release(data);
        } else if (left < 0) {
            throw new IllegalStateException("LOD geometry released more often than retained");
        }
    }

    private static int remaining(List<ByteBuffer> buffers, int quadBytes) {
        int bytes = 0;
        for (ByteBuffer buffer : buffers) {
            // Whole quads only: a torn tail would shift every later vertex.
            bytes += buffer.remaining() - buffer.remaining() % quadBytes;
        }
        return bytes;
    }

    private static void put(ByteBuffer data, List<ByteBuffer> buffers, int quadBytes) {
        for (ByteBuffer buffer : buffers) {
            ByteBuffer source = buffer.duplicate();
            source.limit(source.position()
                    + source.remaining() - source.remaining() % quadBytes);
            data.put(source);
        }
    }
}
