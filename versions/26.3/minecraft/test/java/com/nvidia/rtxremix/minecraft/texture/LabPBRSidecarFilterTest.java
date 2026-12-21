/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.atlas.SpriteResourceLoader;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.client.renderer.texture.atlas.sources.DirectoryLister;
import net.minecraft.client.renderer.texture.atlas.sources.SingleFile;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.metadata.MetadataSectionSerializer;
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LabPBRSidecarFilterTest {

    private static final LabPBRSidecarFilter.DirectorySource BLOCKS =
            new LabPBRSidecarFilter.DirectorySource("block", "");
    private static final LabPBRSidecarFilter.DirectorySource PARTICLES =
            new LabPBRSidecarFilter.DirectorySource("particle", "");

    @Test
    void sidecarsOfAStitchedSpriteAreDroppedAndDiscarded() {
        RecordingOutput atlas = atlasOf(
                "stone", "stone_n", "stone_s",
                "oak_leaves", "oak_leaves_sss");

        new LabPBRSidecarFilter(List.of(BLOCKS)).run(resourcesWithTextures("block",
                "stone", "stone_n", "stone_s",
                "oak_leaves", "oak_leaves_sss"), atlas);

        assertEquals(ids("stone", "oak_leaves"), atlas.sprites());
        assertEquals(ids("stone_n", "stone_s", "oak_leaves_sss"), atlas.discarded);
    }

    /**
     * A particle atlas ({@code source:"particle", prefix:""}) stitches {@code flame.png} and its LabPBR
     * sidecar as sprites {@code flame} and {@code flame_s}. The sidecar is a file-backed stitched sprite, so it
     * is dropped; the base stays.
     */
    @Test
    void aSidecarStitchedByAParticleDirectorySourceIsDropped() {
        RecordingOutput atlas = atlasOf("flame", "flame_s");

        new LabPBRSidecarFilter(List.of(PARTICLES)).run(resourcesWithTextures("particle",
                "flame", "flame_s"), atlas);

        assertEquals(ids("flame"), atlas.sprites());
        assertEquals(ids("flame_s"), atlas.discarded);
    }

    /**
     * A directory source with a prefix strips it before resolving the file, so the sidecar is found under
     * the unprefixed name and dropped.
     */
    @Test
    void aSidecarUnderADirectoryPrefixIsDroppedUsingThePrefixedFile() {
        RecordingOutput atlas = atlasOf("particle_flame", "particle_flame_s");

        new LabPBRSidecarFilter(List.of(new LabPBRSidecarFilter.DirectorySource("particle", "particle_")))
                .run(resourcesWithTextures("particle", "flame", "flame_s"), atlas);

        assertEquals(ids("particle_flame"), atlas.sprites());
        assertEquals(ids("particle_flame_s"), atlas.discarded);
    }

    /** Vanilla's enchanting glyph particles are lettered {@code sga_a} to {@code sga_z}, with no {@code sga}. */
    @Test
    void aSuffixedSpriteWithoutItsBaseStays() {
        RecordingOutput atlas = atlasOf("sga_m", "sga_n", "sga_s", "flame");

        new LabPBRSidecarFilter(List.of(PARTICLES)).run(resourcesWithTextures("particle",
                "sga_m", "sga_n", "sga_s", "flame"), atlas);

        assertEquals(ids("sga_m", "sga_n", "sga_s", "flame"), atlas.sprites());
        assertEquals(Set.of(), atlas.discarded);
    }

    @Test
    void theBaseIsLookedUpInTheSidecarsOwnNamespace() {
        RecordingOutput atlas = new RecordingOutput();
        atlas.add(Identifier.withDefaultNamespace("block/stone"));
        atlas.add(Identifier.fromNamespaceAndPath("other", "block/stone_n"));

        new LabPBRSidecarFilter(List.of(BLOCKS)).run(new FakeResourceManager(Set.of(
                textureFile("minecraft", "block/stone"),
                textureFile("other", "block/stone_n"))), atlas);

        // The suffix's base is looked up as other:block/stone, which the atlas does not hold, so the sprite
        // stays even though minecraft:block/stone and its own texture file do exist.
        assertEquals(Set.of(Identifier.withDefaultNamespace("block/stone"),
                Identifier.fromNamespaceAndPath("other", "block/stone_n")), atlas.sprites());
    }

    @Test
    void namesThatOnlyEndInTheSuffixLettersStay() {
        RecordingOutput atlas = atlasOf(
                "furnace_front", "furnace_front_on",
                "gras", "grass",
                "tnt_side", "tnt_sides");

        new LabPBRSidecarFilter(List.of(BLOCKS)).run(resourcesWithTextures("block",
                "furnace_front", "furnace_front_on",
                "gras", "grass",
                "tnt_side", "tnt_sides"), atlas);

        assertEquals(6, atlas.sprites().size());
    }

    @Test
    void aTextureNamedLikeASidecarKeepsItsOwnSidecars() {
        RecordingOutput atlas = atlasOf("pipe_s", "pipe_s_n");

        new LabPBRSidecarFilter(List.of(BLOCKS)).run(resourcesWithTextures("block", "pipe_s", "pipe_s_n"), atlas);

        assertEquals(ids("pipe_s"), atlas.sprites());
    }

    /**
     * A {@code single} source aliases stone as {@code panel_n}; no directory source maps that name to a texture
     * file of its own, so the alias stays even though {@code panel} exists in the same atlas.
     */
    @Test
    void aColourAliasEndingInASidecarSuffixWithoutItsOwnTextureFileStays() {
        FakeResourceManager resourceManager = new FakeResourceManager(Set.of(
                textureFile("minecraft", "block/dirt"),
                textureFile("minecraft", "block/stone")));

        RecordingOutput atlas = new RecordingOutput();
        new SingleFile(Identifier.withDefaultNamespace("block/dirt"),
                Optional.of(Identifier.fromNamespaceAndPath("atlas_repro", "block/panel")))
                .run(resourceManager, atlas);
        new SingleFile(Identifier.withDefaultNamespace("block/stone"),
                Optional.of(Identifier.fromNamespaceAndPath("atlas_repro", "block/panel_n")))
                .run(resourceManager, atlas);

        new LabPBRSidecarFilter(List.of(BLOCKS)).run(resourceManager, atlas);

        assertEquals(Set.of(
                Identifier.fromNamespaceAndPath("atlas_repro", "block/panel"),
                Identifier.fromNamespaceAndPath("atlas_repro", "block/panel_n")), atlas.sprites());
        assertEquals(Set.of(), atlas.discarded);
    }

    private static RecordingOutput atlasOf(String... paths) {
        RecordingOutput output = new RecordingOutput();
        for (String path : paths) {
            output.add(Identifier.withDefaultNamespace(path));
        }
        return output;
    }

    private static Set<Identifier> ids(String... paths) {
        Set<Identifier> ids = new HashSet<>();
        for (String path : paths) {
            ids.add(Identifier.withDefaultNamespace(path));
        }
        return ids;
    }

    /**
     * A manager holding {@code textures/<source>/<path>.png} for each default-namespace path, as a directory
     * source with the given folder and an empty prefix would stitch.
     */
    private static FakeResourceManager resourcesWithTextures(String source, String... paths) {
        Set<Identifier> textureFiles = new HashSet<>();
        for (String path : paths) {
            textureFiles.add(textureFile("minecraft", source + "/" + path));
        }
        return new FakeResourceManager(textureFiles);
    }

    private static Identifier textureFile(String namespace, String path) {
        return Identifier.fromNamespaceAndPath(namespace, "textures/" + path + ".png");
    }

    private record FakeResourceManager(Set<Identifier> textureFiles) implements ResourceManager {
        private static final Resource TEXTURE_FILE =
                new Resource(new FakePack(), () -> new ByteArrayInputStream(new byte[0]));

        @Override
        public Set<String> getNamespaces() {
            return Set.of();
        }

        @Override
        public Optional<Resource> getResource(Identifier id) {
            return textureFiles.contains(id) ? Optional.of(TEXTURE_FILE) : Optional.empty();
        }

        @Override
        public List<Resource> getResourceStack(Identifier id) {
            return textureFiles.contains(id) ? List.of(TEXTURE_FILE) : List.of();
        }

        @Override
        public Map<Identifier, Resource> listResources(String startingPath,
                                                             Predicate<Identifier> allowedPathPredicate) {
            return Map.of();
        }

        @Override
        public Map<Identifier, List<Resource>> listResourceStacks(String startingPath,
                                                                        Predicate<Identifier> allowedPathPredicate) {
            return Map.of();
        }

        @Override
        public Stream<PackResources> listPacks() {
            return Stream.empty();
        }
    }

    private record FakePack() implements PackResources {
        @Override
        public IoSupplier<InputStream> getRootResource(String... segments) {
            return null;
        }

        @Override
        public IoSupplier<InputStream> getResource(PackType type, Identifier id) {
            return null;
        }

        @Override
        public void listResources(PackType type, String namespace, String prefix, ResourceOutput consumer) {
        }

        @Override
        public Set<String> getNamespaces(PackType type) {
            return Set.of();
        }

        @Override
        public <T> T getMetadataSection(MetadataSectionSerializer<T> serializer) throws IOException {
            return null;
        }

        @Override
        public PackLocationInfo location() {
            return new PackLocationInfo("test", Component.literal("test"), PackSource.DEFAULT,
                    Optional.<KnownPack>empty());
        }

        @Override
        public void close() {
        }
    }

    /** The sprite list an atlas hands its sources, recording which suppliers a source discards. */
    private static final class RecordingOutput implements SpriteSource.Output {
        private final Map<Identifier, SpriteSource.DiscardableLoader> suppliers = new LinkedHashMap<>();
        final Set<Identifier> discarded = new HashSet<>();

        void add(Identifier id) {
            add(id, new SpriteSource.DiscardableLoader() {
                @Override
                public SpriteContents get(SpriteResourceLoader loader) {
                    throw new AssertionError("the filter must not load a sprite");
                }

                @Override
                public void discard() {
                    discarded.add(id);
                }
            });
        }

        Set<Identifier> sprites() {
            return suppliers.keySet();
        }

        @Override
        public void add(Identifier id, SpriteSource.DiscardableLoader supplier) {
            suppliers.put(id, supplier);
        }

        @Override
        public void removeAll(Predicate<Identifier> predicate) {
            Iterator<Map.Entry<Identifier, SpriteSource.DiscardableLoader>> entries = suppliers.entrySet().iterator();
            while (entries.hasNext()) {
                Map.Entry<Identifier, SpriteSource.DiscardableLoader> entry = entries.next();
                if (predicate.test(entry.getKey())) {
                    entry.getValue().discard();
                    entries.remove();
                }
            }
        }
    }
}
