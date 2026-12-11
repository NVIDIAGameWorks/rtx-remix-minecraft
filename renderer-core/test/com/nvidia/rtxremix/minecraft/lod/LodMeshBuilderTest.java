/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterial;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LodMeshBuilderTest {

    private static final int UP = 1;
    private static final int NORTH = 2;
    private static final int SOUTH = 3;
    private static final int STONE = 2;

    private final LodMeshBuilder.Bucket ground = new LodMeshBuilder.Bucket(false);
    private final LodMeshBuilder.Bucket water = new LodMeshBuilder.Bucket(true);

    @AfterEach
    void releaseBuckets() {
        ground.release();
        water.release();
    }

    @Test
    void anUnclippedQuadKeepsItsCornersBelowMinecraftsSurface() {
        ByteBuffer dh = quads(1);
        top(dh, 0, 64, 70, 0, 64, STONE, 0x30, 0x60, 0x90);

        convert(dh, LodMeshBuilder.Clip.NONE, 1024, -512);

        assertEquals(1, ground.quads);
        assertEquals(64f, maxLocal(ground, 0));
        assertEquals(70f - LodMeshBuilder.SINK, ground.vertices.getFloat(4));
        assertEquals(1f, ground.vertices.getFloat(16), "up normal");
        assertEquals(0xFF306090, ground.vertices.getInt(32));
    }

    @Test
    void aMergedQuadLosesOnlyTheChunksMinecraftDraws() {
        ByteBuffer dh = quads(1);
        // World x 0..64 on chunk row z = 0: chunks 0 to 3.
        top(dh, 0, 64, 70, 0, 16, STONE, 1, 1, 1);

        convert(dh, LodMeshBuilder.Clip.disk(0, 0, 1), 0, 0);

        assertEquals(1, ground.quads, "chunks 2 and 3 stay one quad");
        assertEquals(32f, minLocal(ground, 0));
        assertEquals(64f, maxLocal(ground, 0));
    }

    @Test
    void aSideFaceIsClippedWithTheBlockBehindIt() {
        ByteBuffer dh = quads(2);
        // Both faces lie on z = 16: the south face belongs to chunk z = 0, the north face to z = 1.
        side(dh, SOUTH, 0, 16, 60, 70, 16);
        side(dh, NORTH, 0, 16, 60, 70, 16);

        convert(dh, LodMeshBuilder.Clip.disk(0, 0, 0), 0, 0);

        assertEquals(1, ground.quads);
        assertEquals(-1f, ground.vertices.getFloat(20), "the north face survives");
    }

    @Test
    void waterTakesWorldSpaceUvsAndSitsAtAStillSurface() {
        ByteBuffer dh = quads(1);
        top(dh, 0, 16, 63, 0, 16, LodMeshBuilder.WATER_MATERIAL, 0x20, 0x40, 0xC0);

        convert(dh, LodMeshBuilder.Clip.NONE, 160, 0);

        assertEquals(0, ground.quads);
        assertEquals(1, water.quads);
        assertEquals(63f - LodMeshBuilder.SINK - LodMeshBuilder.WATER_SINK, water.vertices.getFloat(4));
        assertEquals(160f / BlockTextureManager.getWaterTileSize(), water.vertices.getFloat(24));
        assertNotEquals(0, water.vertices.getInt(40), "water wraps inside its texture bounds");
    }

    @Test
    void theSignatureChangesOnlyWithTheChunksItRemoves() {
        LodMeshBuilder.Clip near = LodMeshBuilder.Clip.disk(0, 0, 4);
        assertEquals(0, near.signature(1024, 1024, 64), "a far section loses nothing");
        assertEquals(0, LodMeshBuilder.Clip.NONE.signature(0, 0, 64));
        assertEquals(near.signature(0, 0, 64), near.signature(0, 0, 64));
        assertNotEquals(near.signature(0, 0, 64), LodMeshBuilder.Clip.disk(1, 0, 4).signature(0, 0, 64));
        assertEquals(LodMeshBuilder.Clip.disk(10, 10, 1).signature(-64, -64, 64),
                LodMeshBuilder.Clip.disk(20, 20, 1).signature(-64, -64, 64));
    }

    @Test
    void theClipTellsASectionItCoversFromOneItCrosses() {
        LodMeshBuilder.Clip clip = LodMeshBuilder.Clip.disk(0, 0, 4);
        assertTrue(clip.covers(-32, -32, 64), "four chunks around the centre lie inside");
        assertTrue(clip.intersects(-32, -32, 64));
        assertFalse(clip.covers(0, 0, 128), "a section reaching past the radius is only crossed");
        assertTrue(clip.intersects(0, 0, 128));
        assertFalse(clip.intersects(64, 64, 16), "chunk 4, 4 lies outside a radius of 4");
        assertFalse(clip.intersects(1024, 1024, 64));
        assertFalse(LodMeshBuilder.Clip.NONE.covers(0, 0, 64));
        assertFalse(LodMeshBuilder.Clip.NONE.intersects(0, 0, 64));
        LodMeshBuilder.Clip holed = LodMeshBuilder.Clip.of(0, 0, 4, (x, z) -> x != 1 || z != 1);
        assertFalse(holed.covers(0, 0, 32), "a chunk Minecraft has not drawn keeps its LOD");
        assertTrue(holed.covers(-32, -32, 32));
        assertFalse(holed.clips(5, 0), "nothing past the window is clipped");
    }

    @Test
    void waterAloneIsRecutWithoutTheGround() {
        ByteBuffer dh = quads(2);
        // World x 0..64 on chunk row z = 0: chunks 0 to 3, the seabed and the water over it.
        top(dh, 0, 64, 50, 0, 16, STONE, 1, 1, 1);
        top(dh, 0, 64, 63, 0, 16, LodMeshBuilder.WATER_MATERIAL, 0x20, 0x40, 0xC0);
        dh.flip();
        LodGeometry geometry = LodGeometry.copyOf(List.of(dh), List.of());
        try {
            assertArrayEquals(new int[] {1}, geometry.waterQuads());

            LodMeshBuilder.convertWater(geometry, LodMeshBuilder.Clip.disk(0, 0, 1), 0, 0, water);
        } finally {
            geometry.release();
        }

        assertEquals(1, water.quads, "chunks 2 and 3 stay one quad");
        assertEquals(32f, minLocal(water, 0));
        assertEquals(64f, maxLocal(water, 0));
        assertEquals(0, ground.quads, "the seabed is not built again");
    }

    @Test
    void materialReadinessChecksEachDistinctAtlasTileOnce() {
        ByteBuffer dh = quads(4);
        for (int quad = 0; quad < 4; quad++) {
            top(dh, quad, quad + 1, 64, 0, 1, STONE, 1, 1, 1);
        }
        int[] tileIds = {7, 7, 0xFFFE, 0xFFFE};
        for (int quad = 0; quad < tileIds.length; quad++) {
            dh.putShort(quad * LodMeshBuilder.DH_QUAD_BYTES + LodMeshBuilder.TILE_ID_OFFSET,
                    (short) tileIds[quad]);
        }
        dh.flip();

        LodGeometry geometry = LodGeometry.copyOf(List.of(dh), List.of());
        List<Integer> checked = new ArrayList<>();
        boolean[] highTileMissing = {false};
        LodMaterialResolver materials = new LodMaterialResolver() {
            @Override
            public com.nvidia.rtxremix.minecraft.asset.RemixMaterial material(
                    boolean translucent, boolean cutout) {
                return null;
            }

            @Override
            public boolean hasMaterial(int tileId) {
                checked.add(tileId);
                return !highTileMissing[0] || tileId != 0xFFFE;
            }

            @Override
            public LodAtlasLayout layout() {
                return new LodAtlasLayout(4096, 4096);
            }
        };
        try {
            assertEquals(2, geometry.materialTileCount());
            assertTrue(geometry.materialsReady(materials));
            assertEquals(List.of(7, 0xFFFE), checked);

            checked.clear();
            assertTrue(geometry.materialsReady(materials));
            assertEquals(List.of(7, 0xFFFE), checked, "the cached list remains unique");

            checked.clear();
            highTileMissing[0] = true;
            assertFalse(geometry.materialsReady(materials));
            assertEquals(List.of(7, 0xFFFE), checked, "an unsigned high tile id still gates the build");
        } finally {
            geometry.release();
        }
    }

    @Test
    void aClipTakesTheColumnsDrawnSinceItWasMade() {
        LodMeshBuilder.Clip clip = LodMeshBuilder.Clip.of(0, 0, 4, (x, z) -> x < 0);
        assertTrue(clip.contains(4, -4));
        assertFalse(clip.contains(5, 0), "past the window");

        LodMeshBuilder.Clip grown = clip.with(new int[] {1, 9, -1}, new int[] {1, 0, 0}, 3);

        assertTrue(grown.clips(1, 1));
        assertFalse(grown.clips(9, 0), "a column past the window is not the clip's to take");
        assertFalse(clip.clips(1, 1), "builds in flight keep the clip they were given");
        assertEquals(LodMeshBuilder.Clip.of(0, 0, 4, (x, z) -> x < 0 || (x == 1 && z == 1)).signature(0, 0, 64),
                grown.signature(0, 0, 64));
        assertSame(clip, clip.with(new int[] {-1, 9}, new int[] {0, 0}, 2), "nothing new, nothing made");
    }

    @Test
    void detailedModelVerticesKeepOffsetsUvsNormalsAndPerVertexColors() {
        ByteBuffer dh = quads24(1);
        detailedVertex(dh, -1, 4, 2, 128, 64, 0, 0x10203040, STONE, UP, 0, 255, 128, 255);
        detailedVertex(dh, 0, 4, 2, 0, 64, 0, 0x50607080, STONE, UP, 255, 255, 128, 255);
        detailedVertex(dh, 0, 5, 2, 0, 0, 0, 0x90A0B0C0, STONE, UP, 255, 0, 128, 255);
        detailedVertex(dh, -1, 5, 2, 128, 0, 0, 0xD0E0F000, STONE, UP, 0, 0, 128, 255);
        dh.flip();
        LodGeometry geometry = LodGeometry.copyOf(List.of(dh), List.of(), List.of(), 24);
        try {
            LodMeshBuilder.convert(geometry, LodMeshBuilder.Clip.NONE, 0, 0, ground, water);
        } finally {
            geometry.release();
        }

        assertEquals(-0.5f, ground.vertices.getFloat(0));
        assertEquals(4.25f - LodMeshBuilder.SINK, ground.vertices.getFloat(4));
        assertEquals(0f, ground.vertices.getFloat(24));
        assertEquals(1f, ground.vertices.getFloat(28));
        assertEquals(0x10203040, ground.vertices.getInt(32));
        assertTrue(ground.vertices.getFloat(16) > 0.99f, "octahedral normal points up");
    }

    @Test
    void explicitUvCutoutWithoutPackedModelNormalKeepsItsFaceNormal() {
        ByteBuffer dh = quads24(1);
        detailedVertex(dh, 0, 4, 0, 0, 0, 0, 0xFFFFFFFF, STONE, UP, 0, 0, 0, 0);
        detailedVertex(dh, 1, 4, 0, 0, 0, 0, 0xFFFFFFFF, STONE, UP, 255, 0, 0, 0);
        detailedVertex(dh, 1, 4, 1, 0, 0, 0, 0xFFFFFFFF, STONE, UP, 255, 255, 0, 0);
        detailedVertex(dh, 0, 4, 1, 0, 0, 0, 0xFFFFFFFF, STONE, UP, 0, 255, 0, 0);
        dh.flip();
        LodGeometry geometry = LodGeometry.copyOf(List.of(dh), List.of(), List.of(), 24);
        try {
            LodMeshBuilder.convert(geometry, LodMeshBuilder.Clip.NONE, 0, 0, ground, water);
        } finally {
            geometry.release();
        }

        assertEquals(0f, ground.vertices.getFloat(12));
        assertEquals(1f, ground.vertices.getFloat(16));
        assertEquals(0f, ground.vertices.getFloat(20));
    }

    @Test
    void loweredDetailedWaterDoesNotReceiveTheLegacyStillWaterSink() {
        ByteBuffer dh = quads24(1);
        detailedBoxVertex(dh, 0, 62, 0, 0, 224, 0, 0xFF2040C0, LodMeshBuilder.WATER_MATERIAL, UP);
        detailedBoxVertex(dh, 1, 62, 0, 0, 224, 0, 0xFF2040C0, LodMeshBuilder.WATER_MATERIAL, UP);
        detailedBoxVertex(dh, 1, 62, 1, 0, 224, 0, 0xFF2040C0, LodMeshBuilder.WATER_MATERIAL, UP);
        detailedBoxVertex(dh, 0, 62, 1, 0, 224, 0, 0xFF2040C0, LodMeshBuilder.WATER_MATERIAL, UP);
        dh.flip();
        LodGeometry geometry = LodGeometry.copyOf(List.of(dh), List.of(), List.of(), 24);
        try {
            LodMeshBuilder.convert(geometry, LodMeshBuilder.Clip.NONE, 0, 0, ground, water);
        } finally {
            geometry.release();
        }

        assertEquals(62f + 224f / 256f - LodMeshBuilder.SINK, water.vertices.getFloat(4));
    }

    @Test
    void slopedDetailedWaterIsClippedAndInterpolatedAtChunkBoundaries() {
        ByteBuffer dh = quads24(1);
        detailedBoxVertex(dh, 0, 62, 0, 0, 128, 0, 0xFF2040C0, LodMeshBuilder.WATER_MATERIAL, UP);
        detailedBoxVertex(dh, 32, 62, 0, 0, 224, 0, 0xFF2040C0, LodMeshBuilder.WATER_MATERIAL, UP);
        detailedBoxVertex(dh, 32, 62, 16, 0, 224, 0, 0xFF2040C0, LodMeshBuilder.WATER_MATERIAL, UP);
        detailedBoxVertex(dh, 0, 62, 16, 0, 128, 0, 0xFF2040C0, LodMeshBuilder.WATER_MATERIAL, UP);
        dh.flip();
        LodGeometry geometry = LodGeometry.copyOf(List.of(dh), List.of(), List.of(), 24);
        try {
            LodMeshBuilder.convert(geometry, LodMeshBuilder.Clip.disk(0, 0, 0), 0, 0, ground, water);
        } finally {
            geometry.release();
        }

        assertEquals(1, water.quads);
        assertEquals(16f, minLocal(water, 0));
        assertEquals(32f, maxLocal(water, 0));
        assertEquals(62f + 176f / 256f - LodMeshBuilder.SINK, water.vertices.getFloat(4));
    }

    @Test
    void geometryKeepsAllThreeDhRenderLanes() {
        ByteBuffer opaque = quads(1);
        ByteBuffer withoutSsao = quads(1);
        ByteBuffer transparent = quads(1);
        top(opaque, 0, 1, 1, 0, 1, STONE, 1, 2, 3);
        top(withoutSsao, 0, 1, 2, 0, 1, STONE, 4, 5, 6);
        top(transparent, 0, 1, 3, 0, 1, STONE, 7, 8, 9);
        opaque.flip();
        withoutSsao.flip();
        transparent.flip();

        LodGeometry geometry = LodGeometry.copyOf(
                List.of(opaque), List.of(withoutSsao), List.of(transparent), 16);
        try {
            assertEquals(LodGeometry.Lane.OPAQUE, geometry.lane(0));
            assertEquals(LodGeometry.Lane.WITHOUT_SSAO, geometry.lane(1));
            assertEquals(LodGeometry.Lane.TRANSPARENT, geometry.lane(2));
        } finally {
            geometry.release();
        }
    }

    @Test
    void atlasBucketMapsLocalUvsIntoTheTileAndCarriesLoopBounds() {
        LodAtlasLayout layout = new LodAtlasLayout(4096, 256);
        LodMeshBuilder.Bucket bucket = new LodMeshBuilder.Bucket(layout, false);
        int tileId = 258;
        try {
            bucket.quad(0, 1, 0, 2, 1, 0, 2, 1, 1, 0, 1, 1,
                    0, 1, 0, -1, -1, -1, -1, 0, 0, false, tileId);

            assertEquals(layout.u(tileId, 0f), bucket.vertices.getFloat(24));
            assertEquals(layout.v(tileId, 0f), bucket.vertices.getFloat(28));
            assertEquals(layout.u(tileId, 2f), bucket.vertices.getFloat(64 + 24));
            assertEquals(layout.boundsMin(tileId), bucket.vertices.getInt(36));
            assertEquals(layout.boundsMax(tileId), bucket.vertices.getInt(40));
        } finally {
            bucket.release();
        }
    }

    @Test
    void tilesWithTheSameDrawStateShareOneRemixSurface() {
        ByteBuffer dh = quads(2);
        top(dh, 0, 1, 64, 0, 1, STONE, 1, 1, 1);
        top(dh, 1, 2, 64, 0, 1, STONE, 1, 1, 1);
        dh.putShort(LodMeshBuilder.TILE_ID_OFFSET, (short) 7);
        dh.putShort(LodMeshBuilder.DH_QUAD_BYTES + LodMeshBuilder.TILE_ID_OFFSET, (short) 300);
        dh.flip();
        LodGeometry geometry = LodGeometry.copyOf(List.of(dh), List.of());
        RemixMaterial shared = new RemixMaterial(MaterialInfo.builder().build());
        LodMaterialResolver materials = resolver(shared, new LodAtlasLayout(4096, 256));
        LodMeshBuilder.Meshes meshes = null;
        try {
            meshes = LodMeshBuilder.build(
                    geometry, LodMeshBuilder.Clip.NONE, 0, 0, materials, null);
            assertEquals(1, meshes.ground().surfaceCount());
        } finally {
            if (meshes != null) meshes.disposeData();
            geometry.release();
        }
    }

    @Test
    void indicesFollowTheDeclaredFaceNormal() {
        ByteBuffer dh = quads(1);
        vertex(dh, 0, 0, 0, 1, 1, 1, STONE, NORTH);
        vertex(dh, 0, 1, 0, 1, 1, 1, STONE, NORTH);
        vertex(dh, 1, 1, 0, 1, 1, 1, STONE, NORTH);
        vertex(dh, 1, 0, 0, 1, 1, 1, STONE, NORTH);
        convert(dh, LodMeshBuilder.Clip.NONE, 0, 0);

        assertEquals(0, ground.indices.getInt(0));
        assertEquals(2, ground.indices.getInt(4));
        assertEquals(1, ground.indices.getInt(8));
    }

    private void convert(ByteBuffer dh, LodMeshBuilder.Clip clip, int originX, int originZ) {
        dh.flip();
        LodGeometry geometry = LodGeometry.copyOf(List.of(dh), List.of());
        try {
            LodMeshBuilder.convert(geometry, clip, originX, originZ, ground, water);
        } finally {
            geometry.release();
        }
    }

    private static ByteBuffer quads(int count) {
        return ByteBuffer.allocate(count * LodMeshBuilder.DH_QUAD_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static ByteBuffer quads24(int count) {
        return ByteBuffer.allocate(count * 4 * 24).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static LodMaterialResolver resolver(RemixMaterial material, LodAtlasLayout layout) {
        return new LodMaterialResolver() {
            @Override
            public RemixMaterial material(boolean translucent, boolean cutout) {
                return material;
            }

            @Override
            public boolean hasMaterial(int tileId) {
                return true;
            }

            @Override
            public LodAtlasLayout layout() {
                return layout;
            }
        };
    }

    private static void detailedVertex(ByteBuffer dh, int x, int y, int z,
                                       int subX, int subY, int subZ, int rgba,
                                       int material, int face, int u, int v,
                                       int normalX, int normalY) {
        detailedVertex(dh, x, y, z, subX, subY, subZ, rgba,
                material, face, u, v, normalX, normalY, 1);
    }

    private static void detailedBoxVertex(ByteBuffer dh, int x, int y, int z,
                                          int subX, int subY, int subZ, int rgba,
                                          int material, int face) {
        detailedVertex(dh, x, y, z, subX, subY, subZ, rgba,
                material, face, 0, 0, 0, 0, 0);
    }

    private static void detailedVertex(ByteBuffer dh, int x, int y, int z,
                                       int subX, int subY, int subZ, int rgba,
                                       int material, int face, int u, int v,
                                       int normalX, int normalY, int flags) {
        dh.putShort((short) x).putShort((short) y).putShort((short) z).putShort((short) 0xF0);
        dh.put((byte) (rgba >>> 16)).put((byte) (rgba >>> 8)).put((byte) rgba).put((byte) (rgba >>> 24));
        dh.put((byte) material).put((byte) face).putShort((short) 1);
        dh.put((byte) subX).put((byte) subY).put((byte) subZ).put((byte) flags);
        dh.put((byte) u).put((byte) v).put((byte) normalX).put((byte) normalY);
    }

    private static void top(ByteBuffer dh, int x0, int x1, int y, int z0, int z1,
                            int material, int r, int g, int b) {
        vertex(dh, x1, y, z0, r, g, b, material, UP);
        vertex(dh, x1, y, z1, r, g, b, material, UP);
        vertex(dh, x0, y, z1, r, g, b, material, UP);
        vertex(dh, x0, y, z0, r, g, b, material, UP);
    }

    private static void side(ByteBuffer dh, int face, int x0, int x1, int y0, int y1, int z) {
        vertex(dh, x0, y0, z, 9, 9, 9, STONE, face);
        vertex(dh, x0, y1, z, 9, 9, 9, STONE, face);
        vertex(dh, x1, y1, z, 9, 9, 9, STONE, face);
        vertex(dh, x1, y0, z, 9, 9, 9, STONE, face);
    }

    private static void vertex(ByteBuffer dh, int x, int y, int z, int r, int g, int b,
                               int material, int face) {
        dh.putShort((short) x).putShort((short) y).putShort((short) z).putShort((short) 0xF0);
        dh.put((byte) r).put((byte) g).put((byte) b).put((byte) 255);
        dh.put((byte) material).put((byte) face).putShort((short) 0);
    }

    private static float minLocal(LodMeshBuilder.Bucket bucket, int axisOffset) {
        float min = Float.MAX_VALUE;
        for (int v = 0; v < bucket.quads * 4; v++) {
            min = Math.min(min, bucket.vertices.getFloat(v * 64 + axisOffset));
        }
        return min;
    }

    private static float maxLocal(LodMeshBuilder.Bucket bucket, int axisOffset) {
        float max = -Float.MAX_VALUE;
        for (int v = 0; v < bucket.quads * 4; v++) {
            max = Math.max(max, bucket.vertices.getFloat(v * 64 + axisOffset));
        }
        return max;
    }
}
