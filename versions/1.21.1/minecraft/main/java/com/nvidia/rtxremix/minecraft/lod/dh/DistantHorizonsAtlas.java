/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod.dh;

import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiBlockTextureAtlas;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/**
 * CPU mirror of Distant Horizons' block-ratio atlas. DH writes it on the render thread;
 * Remix reads immutable snapshots when it publishes or patches the matching texture.
 */
final class DistantHorizonsAtlas implements IDhApiBlockTextureAtlas {

    static final int TILE_SIZE = 16;
    static final int TILES_PER_ROW = 256;
    static final int TILE_BYTES = TILE_SIZE * TILE_SIZE * 4;

    record Tile(int id, byte[] rgba) {}
    record Snapshot(int width, int height, long generation, List<Tile> tiles) {}

    private int width;
    private int height;
    private final byte[][] tiles = new byte[1 << 16][];
    private final long[] tileGenerations = new long[1 << 16];
    private final BitSet changedTiles = new BitSet(1 << 16);
    private long generation;

    @Override
    public synchronized void tryCreateOrResize(int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Invalid Distant Horizons atlas size " + width + "x" + height);
        }
        if (this.width == width && this.height == height) return;
        if (width != TILES_PER_ROW * TILE_SIZE || height % TILE_SIZE != 0) {
            throw new IllegalArgumentException("Unsupported Distant Horizons atlas layout "
                    + width + "x" + height);
        }
        this.width = width;
        this.height = height;
        // DH marks every tile pending after a resize, so stale tiles may be forgotten now.
        for (int i = 0; i < tiles.length; i++) {
            tiles[i] = null;
            tileGenerations[i] = 0;
        }
        changedTiles.clear();
    }

    @Override
    public synchronized void writeToTexture(ByteBuffer pixels, int destinationX, int destinationY,
                                            int tileWidth, int tileHeight) {
        if (tileWidth != TILE_SIZE || tileHeight != TILE_SIZE
                || destinationX % TILE_SIZE != 0 || destinationY % TILE_SIZE != 0
                || destinationX < 0 || destinationY < 0
                || destinationX + tileWidth > width || destinationY + tileHeight > height) {
            throw new IllegalArgumentException("Unsupported Distant Horizons atlas tile "
                    + tileWidth + "x" + tileHeight + " at " + destinationX + "," + destinationY);
        }
        ByteBuffer source = pixels.duplicate();
        if (source.remaining() < TILE_BYTES) {
            throw new IllegalArgumentException("Distant Horizons atlas write is shorter than its tile");
        }
        int tileId = destinationX / TILE_SIZE + destinationY / TILE_SIZE * TILES_PER_ROW;
        byte[] rgba = new byte[TILE_BYTES];
        source.get(rgba);
        tiles[tileId] = rgba;
        changedTiles.set(tileId);
    }

    @Override
    public void beforeWriteToTexture() {
    }

    @Override
    public synchronized void afterWriteToTexture() {
        if (changedTiles.isEmpty()) return;
        generation++;
        for (int id = changedTiles.nextSetBit(0); id >= 0; id = changedTiles.nextSetBit(id + 1)) {
            tileGenerations[id] = generation;
        }
        changedTiles.clear();
    }

    synchronized Snapshot snapshotAfter(long knownGeneration) {
        if (generation == knownGeneration || width == 0 || height == 0) return null;
        List<Tile> changed = new ArrayList<>();
        for (int id = 0; id < tiles.length; id++) {
            if (tiles[id] != null && tileGenerations[id] > knownGeneration) {
                changed.add(new Tile(id, tiles[id].clone()));
            }
        }
        return new Snapshot(width, height, generation, List.copyOf(changed));
    }

    synchronized long generation() {
        return generation;
    }
}
