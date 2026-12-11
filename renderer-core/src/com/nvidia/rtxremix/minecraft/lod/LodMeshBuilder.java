/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterial;
import com.nvidia.rtxremix.minecraft.asset.RemixMesh;
import com.nvidia.rtxremix.minecraft.asset.RemixMeshSurface;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import com.nvidia.rtxremix.minecraft.util.DirectBufferPool;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns one LOD section's quads into a Remix mesh in section-local space.
 *
 * <p>The input is Distant Horizons' 16- or 24-byte terrain vertex. Both hold
 * positions, light and micro-offset metadata, RGBA colour, material, face, and
 * texture-tile ID. The detailed format adds sub-block positions, explicit UVs,
 * flags, and an octahedral model normal. Four vertices make one quad.
 *
 * <p>Quads over chunks that Minecraft's own terrain covers are cut away, a
 * merged quad split along chunk borders, so the two never draw the same
 * ground. What the clip leaves overlapping is sunk just below Minecraft's
 * surfaces.
 *
 * <p>Water is a mesh of its own. Remix takes each water surface a ray crosses
 * as the other side of the water, so LOD water left under Minecraft's cancels
 * it, and the chunk shows its bed through clear water. The ground can wait a
 * few frames for a builder thread; the water is cut again at once
 * ({@link #buildWater}).
 */
final class LodMeshBuilder {

    static final int DH_VERTEX_BYTES = 16;
    static final int DH_QUAD_BYTES = 4 * DH_VERTEX_BYTES;
    /** Where a quad's first vertex holds its block material id. */
    static final int MATERIAL_OFFSET = 12;
    /** Where a quad's first vertex holds its unsigned block-ratio atlas tile id. */
    static final int TILE_ID_OFFSET = 14;
    /** {@code EDhApiBlockMaterial.WATER}. */
    static final int WATER_MATERIAL = 12;
    static final float SINK = 1f / 32f;
    /** Brings LOD water from the block top down to a still water surface. */
    static final float WATER_SINK = 0.125f;

    private static final int STRIDE = HardcodedVertex.STRIDE;
    private static final int INDEX_BYTES = 6 * Integer.BYTES;
    private static final int NO_BOUNDS = 0;
    private static final int WATER_BOUNDS_MIN = HardcodedVertex.packHalf2x16(0f, 0f);
    private static final int WATER_BOUNDS_MAX = HardcodedVertex.packHalf2x16(1f, 1f);

    private static final int DOWN = 0;
    private static final int UP = 1;
    private static final int NORTH = 2;
    private static final int SOUTH = 3;
    private static final int WEST = 4;
    private static final int EAST = 5;

    /**
     * The chunks where Minecraft's own terrain is drawn, over a square window of them around the
     * camera. LOD terrain gives way there and nowhere else, so it neither lies over Minecraft's
     * terrain nor leaves a ring of neither where chunks have yet to load or a server sends fewer.
     */
    static final class Clip {
        static final Clip NONE = new Clip(0, 0, 0, new long[0]);

        private final int originX;
        private final int originZ;
        private final int size;
        private final long[] bits;

        private Clip(int originX, int originZ, int size, long[] bits) {
            this.originX = originX;
            this.originZ = originZ;
            this.size = size;
            this.bits = bits;
        }

        /** The chunks {@code drawn} accepts within {@code radius} chunks of a centre chunk, each way. */
        static Clip of(int centerX, int centerZ, int radius, ChunkTest drawn) {
            if (radius < 0) return NONE;
            int size = 2 * radius + 1;
            long[] bits = new long[(size * size + 63) >> 6];
            for (int z = 0; z < size; z++) {
                for (int x = 0; x < size; x++) {
                    if (drawn.test(centerX - radius + x, centerZ - radius + z)) {
                        int i = z * size + x;
                        bits[i >> 6] |= 1L << i;
                    }
                }
            }
            return new Clip(centerX - radius, centerZ - radius, size, bits);
        }

        /** Every chunk within a radius of a centre chunk. */
        /**
         * This clip and the chunks given as well, less those outside its window; this clip
         * itself when it gains none. Builds in flight keep the clip they were given.
         */
        Clip with(int[] chunkXs, int[] chunkZs, int count) {
            long[] grown = null;
            for (int n = 0; n < count; n++) {
                if (!contains(chunkXs[n], chunkZs[n]) || clips(chunkXs[n], chunkZs[n])) continue;
                if (grown == null) grown = bits.clone();
                int i = (chunkZs[n] - originZ) * size + chunkXs[n] - originX;
                grown[i >> 6] |= 1L << i;
            }
            return grown == null ? this : new Clip(originX, originZ, size, grown);
        }

        /** Whether a chunk lies in the window, where this clip says what Minecraft's terrain draws. */
        boolean contains(int chunkX, int chunkZ) {
            int x = chunkX - originX;
            int z = chunkZ - originZ;
            return x >= 0 && z >= 0 && x < size && z < size;
        }

        static Clip disk(int centerX, int centerZ, int radius) {
            long squared = (long) radius * radius;
            return of(centerX, centerZ, radius, (x, z) -> {
                long dx = x - centerX;
                long dz = z - centerZ;
                return dx * dx + dz * dz <= squared;
            });
        }

        boolean clips(int chunkX, int chunkZ) {
            if (!contains(chunkX, chunkZ)) return false;
            int i = (chunkZ - originZ) * size + chunkX - originX;
            return (bits[i >> 6] & 1L << i) != 0;
        }

        /** Whether a range of chunks reaches into the window, where some may be clipped. */
        boolean reaches(int chunkX0, int chunkX1, int chunkZ0, int chunkZ1) {
            return chunkX1 >= originX && chunkX0 < originX + size
                    && chunkZ1 >= originZ && chunkZ0 < originZ + size;
        }

        /** Whether this clip removes every chunk of a section's footprint. */
        boolean covers(int minX, int minZ, int width) {
            int x0 = minX >> 4;
            int x1 = (minX + width - 1) >> 4;
            int z0 = minZ >> 4;
            int z1 = (minZ + width - 1) >> 4;
            if (x0 < originX || z0 < originZ || x1 >= originX + size || z1 >= originZ + size) return false;
            for (int cx = x0; cx <= x1; cx++) {
                for (int cz = z0; cz <= z1; cz++) {
                    if (!clips(cx, cz)) return false;
                }
            }
            return true;
        }

        /** Whether this clip removes any chunk of a section's footprint. */
        boolean intersects(int minX, int minZ, int width) {
            return signature(minX, minZ, width) != 0;
        }

        /**
         * Identifies which chunks of a section's footprint this clip removes;
         * 0 when it removes none, so equal signatures build equal meshes.
         */
        long signature(int minX, int minZ, int width) {
            int x0 = Math.max(minX >> 4, originX);
            int x1 = Math.min((minX + width - 1) >> 4, originX + size - 1);
            int z0 = Math.max(minZ >> 4, originZ);
            int z1 = Math.min((minZ + width - 1) >> 4, originZ + size - 1);
            long hash = 0;
            for (int cx = x0; cx <= x1; cx++) {
                for (int cz = z0; cz <= z1; cz++) {
                    if (clips(cx, cz)) {
                        hash = hash * 0x9E3779B97F4A7C15L + (((long) cx << 32) ^ (cz & 0xFFFFFFFFL)) + 1;
                    }
                }
            }
            return hash;
        }
    }

    /** Whether Minecraft's terrain draws a chunk column. */
    @FunctionalInterface
    interface ChunkTest {
        boolean test(int chunkX, int chunkZ);
    }

    /** A section's ground and its water, either null when the clip leaves it no quad. */
    record Meshes(RemixMesh ground, RemixMesh water) {
        static final Meshes NONE = new Meshes(null, null);

        void disposeData() {
            if (ground != null) ground.disposeData();
            if (water != null) water.disposeData();
        }
    }

    private LodMeshBuilder() {}

    /** Builds both meshes. {@code water} may be null, which draws water as ordinary terrain. */
    static Meshes build(LodGeometry geometry, Clip clip, int originX, int originZ,
                        LodMaterialResolver materials, RemixMaterial water) {
        SurfaceBuckets ground = new SurfaceBuckets(materials.layout());
        Bucket waterBucket = water != null ? new Bucket(true) : null;
        RemixMesh groundMesh = null;
        try {
            convert(geometry, clip, originX, originZ, ground, waterBucket);
            groundMesh = ground.toMesh(materials);
            return new Meshes(groundMesh, waterBucket != null ? waterBucket.toMesh(water) : null);
        } catch (RuntimeException | Error failure) {
            if (groundMesh != null) groundMesh.disposeData();
            throw failure;
        } finally {
            ground.release();
            if (waterBucket != null) waterBucket.release();
        }
    }

    /**
     * Builds the water alone, or returns null when the clip leaves none. Cheap enough for the
     * render thread: it reads the water's quads and no others.
     */
    static RemixMesh buildWater(LodGeometry geometry, Clip clip, int originX, int originZ,
                                RemixMaterial water) {
        Bucket bucket = new Bucket(true);
        try {
            convertWater(geometry, clip, originX, originZ, bucket);
            return bucket.toMesh(water);
        } finally {
            bucket.release();
        }
    }

    static void convert(LodGeometry geometry, Clip clip, int originX, int originZ,
                        Bucket ground, Bucket water) {
        ByteBuffer data = geometry.data.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        DecodedQuad decoded = new DecodedQuad();
        DecodedQuad clipped = new DecodedQuad();
        for (int quad = 0; quad < geometry.quadCount; quad++) {
            convertQuad(geometry, data, quad, clip, originX, originZ,
                    ground, water, null, decoded, clipped);
        }
    }

    private static void convert(LodGeometry geometry, Clip clip, int originX, int originZ,
                                SurfaceBuckets ground, Bucket water) {
        ByteBuffer data = geometry.data.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        DecodedQuad decoded = new DecodedQuad();
        DecodedQuad clipped = new DecodedQuad();
        for (int quad = 0; quad < geometry.quadCount; quad++) {
            convertQuad(geometry, data, quad, clip, originX, originZ,
                    null, water, ground, decoded, clipped);
        }
    }

    static void convertWater(LodGeometry geometry, Clip clip, int originX, int originZ, Bucket water) {
        ByteBuffer data = geometry.data.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        DecodedQuad decoded = new DecodedQuad();
        DecodedQuad clipped = new DecodedQuad();
        for (int quad : geometry.waterQuads()) {
            convertQuad(geometry, data, quad, clip, originX, originZ,
                    water, water, null, decoded, clipped);
        }
    }

    private static void convertQuad(LodGeometry geometry, ByteBuffer data, int quad, Clip clip,
                                    int originX, int originZ,
                                    Bucket ground, Bucket water, SurfaceBuckets surfaces,
                                    DecodedQuad decoded, DecodedQuad clipped) {
        int base = quad * geometry.quadBytes;
        int material = data.get(base + MATERIAL_OFFSET) & 0xFF;
        int tileId = data.getShort(base + TILE_ID_OFFSET) & 0xFFFF;
        int face = data.get(base + 13);
        if (face < DOWN || face > EAST) return;
        boolean translucent = geometry.lane(quad) == LodGeometry.Lane.TRANSPARENT;
        if (geometry.vertexBytes == 24 && decodeDetailed(data, base, decoded)) {
            Bucket terrain = surfaces != null
                    ? surfaces.bucket(translucent, decoded.explicitUv) : ground;
            Bucket selected = material == WATER_MATERIAL && water != null ? water : terrain;
            if (!decoded.explicitUv) {
                emitDetailedClipped(face, decoded, clipped,
                        clip, originX, originZ, selected, tileId);
                return;
            }
            float centerX = 0f;
            float centerZ = 0f;
            for (int vertex = 0; vertex < 4; vertex++) {
                centerX += decoded.positions[vertex * 3];
                centerZ += decoded.positions[vertex * 3 + 2];
            }
            int chunkX = Math.floorDiv((int) Math.floor(originX + centerX * 0.25f), 16);
            int chunkZ = Math.floorDiv((int) Math.floor(originZ + centerZ * 0.25f), 16);
            if (!clip.clips(chunkX, chunkZ)) {
                selected.quad(decoded, 0f, originX, originZ, tileId);
            }
            return;
        }
        Bucket terrain = surfaces != null ? surfaces.bucket(translucent, false) : ground;
        Bucket selected = material == WATER_MATERIAL && water != null ? water : terrain;
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
        int lowColor = 0, highColor = 0;
        boolean microOffset = false;
        for (int v = 0; v < 4; v++) {
            int at = base + v * geometry.vertexBytes;
            int x = data.getShort(at) & 0xFFFF;
            int y = data.getShort(at + 2) & 0xFFFF;
            int z = data.getShort(at + 4) & 0xFFFF;
            x0 = Math.min(x0, x); x1 = Math.max(x1, x);
            int color = vertexColor(data, at);
            if (y < y0) {
                y0 = y;
                lowColor = color;
            }
            if (y > y1) {
                y1 = y;
                highColor = color;
            }
            z0 = Math.min(z0, z); z1 = Math.max(z1, z);
            microOffset |= (data.getShort(at + 6) & 0xFF00) != 0;
        }
        if (y0 == y1) highColor = lowColor;
        emitClipped(face, originX + x0, originX + x1, y0, y1, originZ + z0, originZ + z1,
                clip, originX, originZ, lowColor, highColor, microOffset, selected, tileId);
    }

    private static int vertexColor(ByteBuffer data, int at) {
        return (data.get(at + 11) & 0xFF) << 24
                | (data.get(at + 8) & 0xFF) << 16
                | (data.get(at + 9) & 0xFF) << 8
                | (data.get(at + 10) & 0xFF);
    }

    /**
     * Decodes model, cut-out, and sub-block-offset vertices. Returns false for a plain box face,
     * which stays on the merged allocation-free clipping path.
     */
    private static boolean decodeDetailed(ByteBuffer data, int base, DecodedQuad decoded) {
        boolean detailed = false;
        int flags = data.get(base + 19) & 0xFF;
        boolean model = (flags & 1) != 0;
        boolean flatNearSide = (flags & 2) != 0;
        decoded.explicitUv = model;
        for (int vertex = 0; vertex < 4; vertex++) {
            int at = base + vertex * 24;
            int x = model ? data.getShort(at) : data.getShort(at) & 0xFFFF;
            int y = model ? data.getShort(at + 2) : data.getShort(at + 2) & 0xFFFF;
            int z = model ? data.getShort(at + 4) : data.getShort(at + 4) & 0xFFFF;
            int subX = data.get(at + 16) & 0xFF;
            int subY = data.get(at + 17) & 0xFF;
            int subZ = data.get(at + 18) & 0xFF;
            float xWithSub = x + subX / 256f;
            float yWithSub = y + subY / 256f;
            float zWithSub = z + subZ / 256f;
            int micro = (data.getShort(at + 6) & 0xFF00) >>> 8;
            float microX = (micro & 1) != 0 ? ((micro & 2) != 0 ? -0.01f : 0.01f) : 0f;
            float microZ = (micro & 16) != 0 ? ((micro & 32) != 0 ? -0.01f : 0.01f) : 0f;
            detailed |= model || subX != 0 || subY != 0 || subZ != 0;
            decoded.blockPositions[vertex * 3] = xWithSub;
            decoded.blockPositions[vertex * 3 + 1] = yWithSub;
            decoded.blockPositions[vertex * 3 + 2] = zWithSub;
            decoded.positions[vertex * 3] = xWithSub + microX;
            decoded.positions[vertex * 3 + 1] = yWithSub - SINK;
            decoded.positions[vertex * 3 + 2] = zWithSub + microZ;
            decoded.colors[vertex] = (data.get(at + 11) & 0xFF) << 24
                    | (data.get(at + 8) & 0xFF) << 16
                    | (data.get(at + 9) & 0xFF) << 8
                    | data.get(at + 10) & 0xFF;
            decoded.uvs[vertex * 2] = (data.get(at + 20) & 0xFF) / 255f;
            decoded.uvs[vertex * 2 + 1] = (data.get(at + 21) & 0xFF) / 255f;
            if (!model) {
                boxUv(xWithSub, yWithSub, zWithSub,
                        data.get(base + 13) & 0xFF, decoded.uvs, vertex * 2);
            }
        }
        if (!detailed) return false;

        if (model) {
            short packedNormal = data.getShort(base + 22);
            // DH uses the explicit-UV flag for both model and cut-out box quads.
            // Cut-outs leave the packed model normal at zero and retain their
            // ordinary face index.
            if (packedNormal != 0) {
                decodeOctahedralNormal(packedNormal, decoded.normal);
            } else {
                faceNormal(data.get(base + 13) & 0xFF, decoded.normal);
            }
            if (flatNearSide) {
                for (int vertex = 0; vertex < 4; vertex++) {
                    decoded.positions[vertex * 3] += decoded.normal[0] * 0.001f;
                    decoded.positions[vertex * 3 + 1] += decoded.normal[1] * 0.001f;
                    decoded.positions[vertex * 3 + 2] += decoded.normal[2] * 0.001f;
                }
            }
        } else {
            faceNormal(data.get(base + 13) & 0xFF, decoded.normal);
        }
        return true;
    }

    private static void decodeOctahedralNormal(short packed, float[] normal) {
        float x = ((packed & 0xFF) / 255f) * 2f - 1f;
        float y = (((packed >>> 8) & 0xFF) / 255f) * 2f - 1f;
        float z = 1f - Math.abs(x) - Math.abs(y);
        if (z < 0f) {
            float oldX = x;
            x = (1f - Math.abs(y)) * Math.copySign(1f, oldX);
            y = (1f - Math.abs(oldX)) * Math.copySign(1f, y);
        }
        float inverseLength = 1f / (float) Math.sqrt(x * x + y * y + z * z);
        normal[0] = x * inverseLength;
        normal[1] = y * inverseLength;
        normal[2] = z * inverseLength;
    }

    private static void faceNormal(int face, float[] normal) {
        normal[0] = face == EAST ? 1f : face == WEST ? -1f : 0f;
        normal[1] = face == UP ? 1f : face == DOWN ? -1f : 0f;
        normal[2] = face == SOUTH ? 1f : face == NORTH ? -1f : 0f;
    }

    private static void boxUv(float x, float y, float z, int face, float[] uvs, int at) {
        switch (face) {
            case DOWN -> { uvs[at] = x; uvs[at + 1] = 1f - z; }
            case UP -> { uvs[at] = x; uvs[at + 1] = z; }
            case NORTH -> { uvs[at] = 1f - x; uvs[at + 1] = 1f - y; }
            case SOUTH -> { uvs[at] = x; uvs[at + 1] = 1f - y; }
            case WEST -> { uvs[at] = z; uvs[at + 1] = 1f - y; }
            default -> { uvs[at] = 1f - z; uvs[at + 1] = 1f - y; }
        }
    }

    /** Clips a lowered/sloped box face while interpolating all of DH's per-vertex attributes. */
    private static void emitDetailedClipped(int face, DecodedQuad source, DecodedQuad output,
                                            Clip clip, int originX, int originZ, Bucket bucket,
                                            int tileId) {
        float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
        float minZ = Float.POSITIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        for (int vertex = 0; vertex < 4; vertex++) {
            minX = Math.min(minX, source.blockPositions[vertex * 3]);
            maxX = Math.max(maxX, source.blockPositions[vertex * 3]);
            minZ = Math.min(minZ, source.blockPositions[vertex * 3 + 2]);
            maxZ = Math.max(maxZ, source.blockPositions[vertex * 3 + 2]);
        }
        boolean horizontal = face == DOWN || face == UP;
        boolean alongX = horizontal || face == NORTH || face == SOUTH;
        float runMin = alongX ? minX : minZ;
        float runMax = alongX ? maxX : maxZ;
        float rowMin;
        float rowMax;
        if (horizontal) {
            rowMin = minZ;
            rowMax = maxZ;
        } else {
            float plane = alongX ? minZ : minX;
            float owner = (face == NORTH || face == WEST) ? plane : Math.nextDown(plane);
            rowMin = owner;
            rowMax = Math.nextUp(owner);
        }

        int worldRun0 = (alongX ? originX : originZ) + floorBlock(runMin);
        int worldRun1 = (alongX ? originX : originZ) + ceilBlock(runMax) - 1;
        int worldRow0 = (alongX ? originZ : originX) + floorBlock(rowMin);
        int worldRow1 = (alongX ? originZ : originX) + ceilBlock(rowMax) - 1;
        int cellRun0 = Math.floorDiv(worldRun0, 16);
        int cellRun1 = Math.floorDiv(worldRun1, 16);
        int cellRow0 = Math.floorDiv(worldRow0, 16);
        int cellRow1 = Math.floorDiv(worldRow1, 16);
        if (alongX ? !clip.reaches(cellRun0, cellRun1, cellRow0, cellRow1)
                : !clip.reaches(cellRow0, cellRow1, cellRun0, cellRun1)) {
            bucket.quad(source, 0f, originX, originZ, tileId);
            return;
        }

        for (int row = cellRow0; row <= cellRow1; row++) {
            int run = cellRun0;
            while (run <= cellRun1) {
                if (clipsCell(clip, alongX, run, row)) {
                    run++;
                    continue;
                }
                int end = run;
                while (end + 1 <= cellRun1 && !clipsCell(clip, alongX, end + 1, row)) end++;
                float localRun0 = Math.max(runMin,
                        (run << 4) - (alongX ? originX : originZ));
                float localRun1 = Math.min(runMax,
                        ((end + 1) << 4) - (alongX ? originX : originZ));
                if (horizontal) {
                    float localRow0 = Math.max(rowMin,
                            (row << 4) - (alongX ? originZ : originX));
                    float localRow1 = Math.min(rowMax,
                            ((row + 1) << 4) - (alongX ? originZ : originX));
                    sampleHorizontal(source, output, minX, maxX, minZ, maxZ,
                            localRun0, localRun1, localRow0, localRow1);
                } else {
                    sampleSide(source, output, alongX, runMin, runMax, localRun0, localRun1);
                }
                bucket.quad(output, 0f, originX, originZ, tileId);
                run = end + 1;
            }
        }
    }

    private static int floorBlock(float value) {
        return (int) Math.floor(value);
    }

    private static int ceilBlock(float value) {
        return (int) Math.ceil(value);
    }

    private static void sampleHorizontal(DecodedQuad source, DecodedQuad output,
                                         float minX, float maxX, float minZ, float maxZ,
                                         float x0, float x1, float z0, float z1) {
        int i00 = corner(source, true, minX, true, minZ);
        int i10 = corner(source, true, maxX, true, minZ);
        int i11 = corner(source, true, maxX, true, maxZ);
        int i01 = corner(source, true, minX, true, maxZ);
        float inverseX = maxX == minX ? 0f : 1f / (maxX - minX);
        float inverseZ = maxZ == minZ ? 0f : 1f / (maxZ - minZ);
        sample(source, output, 0, i00, i10, i11, i01,
                (x0 - minX) * inverseX, (z0 - minZ) * inverseZ);
        sample(source, output, 1, i00, i10, i11, i01,
                (x1 - minX) * inverseX, (z0 - minZ) * inverseZ);
        sample(source, output, 2, i00, i10, i11, i01,
                (x1 - minX) * inverseX, (z1 - minZ) * inverseZ);
        sample(source, output, 3, i00, i10, i11, i01,
                (x0 - minX) * inverseX, (z1 - minZ) * inverseZ);
    }

    private static void sampleSide(DecodedQuad source, DecodedQuad output, boolean alongX,
                                   float runMin, float runMax, float clippedMin, float clippedMax) {
        int minLow = -1, minHigh = -1, maxLow = -1, maxHigh = -1;
        for (int vertex = 0; vertex < 4; vertex++) {
            float run = source.blockPositions[vertex * 3 + (alongX ? 0 : 2)];
            if (Math.abs(run - runMin) <= Math.abs(run - runMax)) {
                if (minLow < 0 || source.blockPositions[vertex * 3 + 1]
                        < source.blockPositions[minLow * 3 + 1]) {
                    minHigh = minLow;
                    minLow = vertex;
                } else {
                    minHigh = vertex;
                }
            } else if (maxLow < 0 || source.blockPositions[vertex * 3 + 1]
                    < source.blockPositions[maxLow * 3 + 1]) {
                maxHigh = maxLow;
                maxLow = vertex;
            } else {
                maxHigh = vertex;
            }
        }
        float inverseRun = runMax == runMin ? 0f : 1f / (runMax - runMin);
        float u0 = (clippedMin - runMin) * inverseRun;
        float u1 = (clippedMax - runMin) * inverseRun;
        sample(source, output, 0, minLow, maxLow, maxHigh, minHigh, u0, 0f);
        sample(source, output, 1, minLow, maxLow, maxHigh, minHigh, u1, 0f);
        sample(source, output, 2, minLow, maxLow, maxHigh, minHigh, u1, 1f);
        sample(source, output, 3, minLow, maxLow, maxHigh, minHigh, u0, 1f);
    }

    private static int corner(DecodedQuad source, boolean useX, float x,
                              boolean useZ, float z) {
        int best = 0;
        float bestDistance = Float.POSITIVE_INFINITY;
        for (int vertex = 0; vertex < 4; vertex++) {
            float distance = 0f;
            if (useX) distance += Math.abs(source.blockPositions[vertex * 3] - x);
            if (useZ) distance += Math.abs(source.blockPositions[vertex * 3 + 2] - z);
            if (distance < bestDistance) {
                best = vertex;
                bestDistance = distance;
            }
        }
        return best;
    }

    private static void sample(DecodedQuad source, DecodedQuad output, int destination,
                               int i00, int i10, int i11, int i01, float u, float v) {
        for (int axis = 0; axis < 3; axis++) {
            output.blockPositions[destination * 3 + axis] = bilinear(
                    source.blockPositions[i00 * 3 + axis], source.blockPositions[i10 * 3 + axis],
                    source.blockPositions[i11 * 3 + axis], source.blockPositions[i01 * 3 + axis], u, v);
            output.positions[destination * 3 + axis] = bilinear(
                    source.positions[i00 * 3 + axis], source.positions[i10 * 3 + axis],
                    source.positions[i11 * 3 + axis], source.positions[i01 * 3 + axis], u, v);
        }
        for (int axis = 0; axis < 2; axis++) {
            output.uvs[destination * 2 + axis] = bilinear(
                    source.uvs[i00 * 2 + axis], source.uvs[i10 * 2 + axis],
                    source.uvs[i11 * 2 + axis], source.uvs[i01 * 2 + axis], u, v);
        }
        output.colors[destination] = bilinearColor(
                source.colors[i00], source.colors[i10], source.colors[i11], source.colors[i01], u, v);
        System.arraycopy(source.normal, 0, output.normal, 0, 3);
        output.explicitUv = false;
    }

    private static float bilinear(float c00, float c10, float c11, float c01, float u, float v) {
        return (c00 + (c10 - c00) * u) * (1f - v) + (c01 + (c11 - c01) * u) * v;
    }

    private static int bilinearColor(int c00, int c10, int c11, int c01, float u, float v) {
        int color = 0;
        for (int shift = 0; shift < 32; shift += 8) {
            int value = Math.round(bilinear(
                    (c00 >>> shift) & 0xFF, (c10 >>> shift) & 0xFF,
                    (c11 >>> shift) & 0xFF, (c01 >>> shift) & 0xFF, u, v));
            color |= Math.clamp(value, 0, 255) << shift;
        }
        return color;
    }

    private static final class DecodedQuad {
        final float[] blockPositions = new float[12];
        final float[] positions = new float[12];
        final float[] uvs = new float[8];
        final float[] normal = new float[3];
        final int[] colors = new int[4];
        boolean explicitUv;
    }

    /**
     * Emits one decoded quad, given in world block coordinates on x and z and
     * section-local on y, minus the chunks the clip removes. Takes the quad's
     * bounds as plain ints so a section's thousands of quads allocate nothing.
     */
    private static void emitClipped(int face, int x0, int x1, int y0, int y1, int z0, int z1,
                                    Clip clip, int originX, int originZ,
                                    int lowColor, int highColor, boolean microOffset, Bucket bucket,
                                    int tileId) {
        boolean horizontal = face == DOWN || face == UP;
        boolean alongX = horizontal || face == NORTH || face == SOUTH;
        // Cells run along the quad's horizontal extent; rows are the other horizontal axis.
        int runMin = alongX ? x0 : z0;
        int runMax = alongX ? x1 : z1;
        int rowMin;
        int rowMax;
        if (horizontal) {
            rowMin = z0;
            rowMax = z1;
        } else {
            // A side face belongs to the block behind it: a face looking toward
            // negative coordinates sits on its block's minimum edge.
            int plane = alongX ? z0 : x0;
            int owner = (face == NORTH || face == WEST) ? plane : plane - 1;
            rowMin = owner;
            rowMax = owner + 1;
        }
        int cellRun0 = runMin >> 4;
        int cellRun1 = (runMax - 1) >> 4;
        int cellRow0 = rowMin >> 4;
        int cellRow1 = (rowMax - 1) >> 4;

        if (alongX ? !clip.reaches(cellRun0, cellRun1, cellRow0, cellRow1)
                : !clip.reaches(cellRow0, cellRow1, cellRun0, cellRun1)) {
            emit(face, x0, x1, y0, y1, z0, z1,
                    originX, originZ, lowColor, highColor, microOffset, bucket, tileId);
            return;
        }

        for (int row = cellRow0; row <= cellRow1; row++) {
            int run = cellRun0;
            while (run <= cellRun1) {
                if (clipsCell(clip, alongX, run, row)) {
                    run++;
                    continue;
                }
                int end = run;
                while (end + 1 <= cellRun1 && !clipsCell(clip, alongX, end + 1, row)) end++;
                int a0 = Math.max(runMin, run << 4);
                int a1 = Math.min(runMax, (end + 1) << 4);
                if (horizontal) {
                    int b0 = Math.max(z0, row << 4);
                    int b1 = Math.min(z1, (row + 1) << 4);
                    emit(face, a0, a1, y0, y1, b0, b1,
                            originX, originZ, lowColor, highColor, microOffset, bucket, tileId);
                } else if (alongX) {
                    emit(face, a0, a1, y0, y1, z0, z1,
                            originX, originZ, lowColor, highColor, microOffset, bucket, tileId);
                } else {
                    emit(face, x0, x1, y0, y1, a0, a1,
                            originX, originZ, lowColor, highColor, microOffset, bucket, tileId);
                }
                run = end + 1;
            }
        }
    }

    private static boolean clipsCell(Clip clip, boolean alongX, int run, int row) {
        return alongX ? clip.clips(run, row) : clip.clips(row, run);
    }

    private static void emit(int face, int x0, int x1, int y0, int y1, int z0, int z1,
                             int originX, int originZ,
                             int lowColor, int highColor, boolean microOffset, Bucket bucket,
                             int tileId) {
        float lx0 = x0 - originX;
        float lx1 = x1 - originX;
        float lz0 = z0 - originZ;
        float lz1 = z1 - originZ;
        float sink = bucket.water ? SINK + WATER_SINK : SINK;
        float ly0 = y0 - sink;
        float ly1 = y1 - sink;
        switch (face) {
            case DOWN, UP -> bucket.quad(lx0, ly0, lz0, lx1, ly0, lz0, lx1, ly0, lz1, lx0, ly0, lz1,
                    0f, face == UP ? 1f : -1f, 0f,
                    lowColor, lowColor, lowColor, lowColor, originX, originZ, microOffset, tileId);
            case NORTH, SOUTH -> bucket.quad(lx0, ly0, lz0, lx1, ly0, lz0, lx1, ly1, lz0, lx0, ly1, lz0,
                    0f, 0f, face == SOUTH ? 1f : -1f,
                    lowColor, lowColor, highColor, highColor, originX, originZ, microOffset, tileId);
            default -> bucket.quad(lx0, ly0, lz0, lx0, ly0, lz1, lx0, ly1, lz1, lx0, ly1, lz0,
                    face == EAST ? 1f : -1f, 0f, 0f,
                    lowColor, lowColor, highColor, highColor, originX, originZ, microOffset, tileId);
        }
    }

    /** One bucket per draw state; per-vertex bounds select and loop each tile in the shared atlas. */
    private static final class SurfaceBuckets {
        private final Bucket opaque;
        private final Bucket transparent;
        private final Bucket cutoutOpaque;
        private final Bucket cutoutTransparent;

        SurfaceBuckets(LodAtlasLayout layout) {
            opaque = new Bucket(layout, false);
            transparent = new Bucket(layout, false);
            cutoutOpaque = new Bucket(layout, true);
            cutoutTransparent = new Bucket(layout, true);
        }

        Bucket bucket(boolean translucent, boolean cutout) {
            if (cutout) return translucent ? cutoutTransparent : cutoutOpaque;
            return translucent ? transparent : opaque;
        }

        RemixMesh toMesh(LodMaterialResolver materials) {
            List<RemixMeshSurface> surfaces = new ArrayList<>();
            addSurface(surfaces, opaque, materials.material(false, false));
            addSurface(surfaces, transparent, materials.material(true, false));
            addSurface(surfaces, cutoutOpaque, materials.material(false, true));
            addSurface(surfaces, cutoutTransparent, materials.material(true, true));
            return surfaces.isEmpty() ? null : new RemixMesh(surfaces.toArray(RemixMeshSurface[]::new));
        }

        private static void addSurface(List<RemixMeshSurface> surfaces, Bucket bucket,
                                       RemixMaterial material) {
            if (bucket.quads != 0 && material != null) surfaces.add(bucket.toSurface(material));
        }

        void release() {
            opaque.release();
            transparent.release();
            cutoutOpaque.release();
            cutoutTransparent.release();
        }
    }

    /** Growable vertex and index data for one surface, from {@link DirectBufferPool}. */
    static final class Bucket {
        final boolean water;
        final boolean textured;
        final boolean clampUv;
        final LodAtlasLayout layout;
        ByteBuffer vertices;
        ByteBuffer indices;
        int quads;

        Bucket(boolean water) {
            this(water, null, false);
        }

        Bucket(LodAtlasLayout layout, boolean clampUv) {
            this(false, layout, clampUv);
        }

        private Bucket(boolean water, LodAtlasLayout layout, boolean clampUv) {
            this.water = water;
            this.textured = layout != null;
            this.layout = layout;
            this.clampUv = clampUv;
        }

        void quad(float ax, float ay, float az, float bx, float by, float bz,
                  float cx, float cy, float cz, float dx, float dy, float dz,
                  float nx, float ny, float nz,
                  int colorA, int colorB, int colorC, int colorD,
                  int originX, int originZ, boolean microOffset, int tileId) {
            ensureCapacity();
            int vertex = quads * 4;
            int face = normalFace(nx, ny, nz);
            float minX = Math.min(Math.min(ax, bx), Math.min(cx, dx));
            float maxX = Math.max(Math.max(ax, bx), Math.max(cx, dx));
            float minZ = Math.min(Math.min(az, bz), Math.min(cz, dz));
            float maxZ = Math.max(Math.max(az, bz), Math.max(cz, dz));
            if (textured && !water) {
                texturedVertex(vertex, ax, ay, az, nx, ny, nz, face, colorA,
                        microOffset, minX, maxX, minZ, maxZ, tileId);
                texturedVertex(vertex + 1, bx, by, bz, nx, ny, nz, face, colorB,
                        microOffset, minX, maxX, minZ, maxZ, tileId);
                texturedVertex(vertex + 2, cx, cy, cz, nx, ny, nz, face, colorC,
                        microOffset, minX, maxX, minZ, maxZ, tileId);
                texturedVertex(vertex + 3, dx, dy, dz, nx, ny, nz, face, colorD,
                        microOffset, minX, maxX, minZ, maxZ, tileId);
            } else {
                offsetVertex(vertex, ax, ay, az, nx, ny, nz, face, colorA, originX, originZ,
                        microOffset, minX, maxX, minZ, maxZ, tileId);
                offsetVertex(vertex + 1, bx, by, bz, nx, ny, nz, face, colorB, originX, originZ,
                        microOffset, minX, maxX, minZ, maxZ, tileId);
                offsetVertex(vertex + 2, cx, cy, cz, nx, ny, nz, face, colorC, originX, originZ,
                        microOffset, minX, maxX, minZ, maxZ, tileId);
                offsetVertex(vertex + 3, dx, dy, dz, nx, ny, nz, face, colorD, originX, originZ,
                        microOffset, minX, maxX, minZ, maxZ, tileId);
            }
            putIndices(vertex, windingOpposesNormal(
                    ax, ay, az, bx, by, bz, cx, cy, cz, nx, ny, nz));
            quads++;
        }

        private static int normalFace(float nx, float ny, float nz) {
            if (ny < 0f) return DOWN;
            if (ny > 0f) return UP;
            if (nz < 0f) return NORTH;
            if (nz > 0f) return SOUTH;
            return nx < 0f ? WEST : EAST;
        }

        private void texturedVertex(int index, float x, float y, float z,
                                    float nx, float ny, float nz, int face, int color,
                                    boolean microOffset,
                                    float minX, float maxX, float minZ, float maxZ,
                                    int tileId) {
            float u;
            float v;
            switch (face) {
                case DOWN -> { u = x; v = 1f - z; }
                case UP -> { u = x; v = z; }
                case NORTH -> { u = 1f - x; v = 1f - y; }
                case SOUTH -> { u = x; v = 1f - y; }
                case WEST -> { u = z; v = 1f - y; }
                default -> { u = 1f - z; v = 1f - y; }
            }
            vertex(index, offsetX(x, face, microOffset, minX, maxX), y,
                    offsetZ(z, face, microOffset, minZ, maxZ),
                    nx, ny, nz, u, v, color, tileId);
        }

        private void offsetVertex(int index, float x, float y, float z,
                                  float nx, float ny, float nz, int face, int color,
                                  int originX, int originZ, boolean microOffset,
                                  float minX, float maxX, float minZ, float maxZ,
                                  int tileId) {
            float u;
            float v;
            if (water) {
                float tile = BlockTextureManager.getWaterTileSize();
                u = (x + originX) / tile;
                v = (z + originZ) / tile;
            } else {
                u = 0.5f;
                v = 0.5f;
            }
            vertex(index, offsetX(x, face, microOffset, minX, maxX), y,
                    offsetZ(z, face, microOffset, minZ, maxZ),
                    nx, ny, nz, u, v, color, tileId);
        }

        private static float offsetX(float x, int face, boolean offset, float min, float max) {
            if (!offset || face == WEST || face == EAST || min == max) return x;
            return x + (x == min ? -0.01f : 0.01f);
        }

        private static float offsetZ(float z, int face, boolean offset, float min, float max) {
            if (!offset || face == NORTH || face == SOUTH || min == max) return z;
            return z + (z == min ? -0.01f : 0.01f);
        }

        void quad(DecodedQuad decoded, float additionalWaterSink, int originX, int originZ,
                  int tileId) {
            ensureCapacity();
            int first = quads * 4;
            for (int vertex = 0; vertex < 4; vertex++) {
                int position = vertex * 3;
                int uv = vertex * 2;
                float x = decoded.positions[position];
                float y = decoded.positions[position + 1] - (water ? additionalWaterSink : 0f);
                float z = decoded.positions[position + 2];
                float u = decoded.uvs[uv];
                float v = decoded.uvs[uv + 1];
                if (water) {
                    float tile = BlockTextureManager.getWaterTileSize();
                    u = (decoded.blockPositions[position] + originX) / tile;
                    v = (decoded.blockPositions[position + 2] + originZ) / tile;
                }
                vertex(first + vertex, x, y, z,
                        decoded.normal[0], decoded.normal[1], decoded.normal[2],
                        u, v, decoded.colors[vertex], tileId);
            }
            putIndices(first, windingOpposesNormal(
                    decoded.positions[0], decoded.positions[1], decoded.positions[2],
                    decoded.positions[3], decoded.positions[4], decoded.positions[5],
                    decoded.positions[6], decoded.positions[7], decoded.positions[8],
                    decoded.normal[0], decoded.normal[1], decoded.normal[2]));
            quads++;
        }

        private void vertex(int index, float x, float y, float z, float nx, float ny, float nz,
                            float u, float v, int color, int tileId) {
            int boundsMin = NO_BOUNDS;
            int boundsMax = NO_BOUNDS;
            if (textured) {
                if (clampUv) {
                    u = Math.min(u, 0.999f);
                    v = Math.min(v, 0.999f);
                }
                boundsMin = layout.boundsMin(tileId);
                boundsMax = layout.boundsMax(tileId);
                u = layout.u(tileId, u);
                v = layout.v(tileId, v);
            } else if (water) {
                boundsMin = WATER_BOUNDS_MIN;
                boundsMax = WATER_BOUNDS_MAX;
            }
            int at = index * STRIDE;
            vertices.putFloat(at, x);
            vertices.putFloat(at + 4, y);
            vertices.putFloat(at + 8, z);
            vertices.putFloat(at + 12, nx);
            vertices.putFloat(at + 16, ny);
            vertices.putFloat(at + 20, nz);
            vertices.putFloat(at + 24, u);
            vertices.putFloat(at + 28, v);
            vertices.putInt(at + 32, color);
            vertices.putInt(at + 36, boundsMin);
            vertices.putInt(at + 40, boundsMax);
            for (int pad = 44; pad < STRIDE; pad += 4) vertices.putInt(at + pad, 0);
        }

        private static boolean windingOpposesNormal(
                float ax, float ay, float az, float bx, float by, float bz,
                float cx, float cy, float cz, float nx, float ny, float nz) {
            float abx = bx - ax;
            float aby = by - ay;
            float abz = bz - az;
            float acx = cx - ax;
            float acy = cy - ay;
            float acz = cz - az;
            float crossX = aby * acz - abz * acy;
            float crossY = abz * acx - abx * acz;
            float crossZ = abx * acy - aby * acx;
            return crossX * nx + crossY * ny + crossZ * nz < 0f;
        }

        private void putIndices(int vertex, boolean reverse) {
            int at = quads * INDEX_BYTES;
            indices.putInt(at, vertex);
            indices.putInt(at + 4, vertex + (reverse ? 2 : 1));
            indices.putInt(at + 8, vertex + (reverse ? 1 : 2));
            indices.putInt(at + 12, vertex);
            indices.putInt(at + 16, vertex + (reverse ? 3 : 2));
            indices.putInt(at + 20, vertex + (reverse ? 2 : 3));
        }

        private void ensureCapacity() {
            vertices = grow(vertices, (quads + 1) * 4 * STRIDE, quads * 4 * STRIDE);
            indices = grow(indices, (quads + 1) * INDEX_BYTES, quads * INDEX_BYTES);
        }

        private static ByteBuffer grow(ByteBuffer buffer, int needed, int used) {
            if (buffer != null && buffer.capacity() >= needed) return buffer;
            int capacity = Math.max(needed, buffer == null ? 64 * 1024 : buffer.capacity() * 2);
            ByteBuffer grown = DirectBufferPool.acquire(capacity).order(ByteOrder.LITTLE_ENDIAN);
            if (buffer != null) {
                grown.put(0, buffer, 0, used);
                DirectBufferPool.release(buffer);
            }
            return grown;
        }

        /** Hands the data to a new mesh of one surface, which then owns it; null when there is none. */
        RemixMesh toMesh(RemixMaterial material) {
            if (quads == 0) return null;
            RemixMeshSurface surface = toSurface(material);
            return new RemixMesh(new RemixMeshSurface[] {surface});
        }

        RemixMeshSurface toSurface(RemixMaterial material) {
            RemixMeshSurface surface = new RemixMeshSurface(material)
                    .setVertexData(vertices, quads * 4)
                    .setIndexData(indices, quads * 6);
            if (water || textured) surface.setFlags(MeshInfoSurfaceTriangles.TEXCOORD_BOUNDS);
            vertices = null;
            indices = null;
            return surface;
        }

        void release() {
            DirectBufferPool.release(vertices);
            DirectBufferPool.release(indices);
            vertices = null;
            indices = null;
        }
    }
}
