/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod;

import com.nvidia.rtxremix.HardcodedVertex;

/** Immutable mapping from DH's unsigned tile ids and local UVs into its ratio atlas. */
final class LodAtlasLayout {

    static final int TILE_SIZE = 16;
    static final int TILES_PER_ROW = 256;

    private final int width;
    private final int height;
    private final float tileWidth;
    private final float tileHeight;

    LodAtlasLayout(int width, int height) {
        if (width != TILES_PER_ROW * TILE_SIZE || height <= 0 || height % TILE_SIZE != 0) {
            throw new IllegalArgumentException("Unsupported DH ratio atlas layout "
                    + width + "x" + height);
        }
        this.width = width;
        this.height = height;
        this.tileWidth = TILE_SIZE / (float) width;
        this.tileHeight = TILE_SIZE / (float) height;
    }

    int width() {
        return width;
    }

    int height() {
        return height;
    }

    float u(int tileId, float localU) {
        return minU(tileId) + localU * tileWidth;
    }

    float v(int tileId, float localV) {
        return minV(tileId) + localV * tileHeight;
    }

    int boundsMin(int tileId) {
        return HardcodedVertex.packHalf2x16(minU(tileId), minV(tileId));
    }

    int boundsMax(int tileId) {
        return HardcodedVertex.packHalf2x16(minU(tileId) + tileWidth, minV(tileId) + tileHeight);
    }

    private float minU(int tileId) {
        checkTile(tileId);
        return (tileId % TILES_PER_ROW) * tileWidth;
    }

    private float minV(int tileId) {
        checkTile(tileId);
        return (tileId / TILES_PER_ROW) * tileHeight;
    }

    private void checkTile(int tileId) {
        if (tileId < 0 || tileId >= TILES_PER_ROW * (height / TILE_SIZE)) {
            throw new IllegalArgumentException("DH ratio atlas tile " + tileId
                    + " is outside " + width + "x" + height);
        }
    }
}
