/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod;

import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.minecraft.ClientViewDistance;
import com.nvidia.rtxremix.minecraft.asset.RemixInstance;
import com.nvidia.rtxremix.minecraft.asset.RemixInstanceStore;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterial;
import com.nvidia.rtxremix.minecraft.asset.RemixMesh;
import com.nvidia.rtxremix.minecraft.asset.RemixMeshStore;
import com.nvidia.rtxremix.minecraft.lod.dh.DistantHorizonsCompat;
import com.nvidia.rtxremix.minecraft.lod.dh.DistantHorizonsMixinPlugin;
import com.nvidia.rtxremix.minecraft.profiling.PerformanceTimer;
import com.nvidia.rtxremix.minecraft.terrain.ChunkManager;
import com.nvidia.rtxremix.minecraft.terrain.ColumnPublicationOrchestrator;
import com.nvidia.rtxremix.minecraft.terrain.TerrainAssetRetirementQueue;
import com.nvidia.rtxremix.minecraft.terrain.TerrainNativeCallStats;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.NVXGPUMemoryInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Far terrain from an LOD mod, as retained Remix instances beyond Minecraft's
 * own terrain.
 *
 * <p>The LOD mod decides which sections exist, at what detail, and which are
 * drawn; {@link LodSection} carries those decisions over. Here, on the render
 * thread, the copied geometry of a section the mod draws is sent to the builder
 * threads with the current clip, and the finished mesh is installed under a
 * frame budget as one instance, submitted where it is created and again only
 * when it is shown or hidden. Moving into a new chunk rebuilds just the sections
 * whose clipped chunks change.
 *
 * <p>A section's water is an instance of its own, cut to the clip on the render
 * thread in the frame Minecraft's terrain draws a chunk of it, while its ground
 * waits for a builder thread. LOD water left under Minecraft's for those frames
 * showed the chunk's bed through clear water ({@link LodMeshBuilder}).
 *
 * <p>A section the mod hides keeps its geometry and gives up its mesh, so the
 * mesh budget is spent on ground that is drawn ({@link LodSwap}). Its mesh is
 * built when the mod shows it, on a builder thread, after the mod has swapped
 * the sections of one detail for those of another. So a section the mod hides
 * lingers, still drawn, while a section it shows over the same ground awaits its
 * mesh, and a built section is held hidden while one it overlaps lingers: the
 * ground changes detail at once rather than through a hole, or after
 * {@link #MAX_LINGER_FRAMES} at the latest.
 */
public final class LodTerrain {

    private static final Logger LOGGER = LoggerFactory.getLogger(LodTerrain.class);

    private static final long INSTALL_BUDGET_NS = 1_000_000L;
    /**
     * Low-priority threads building meshes. One fell some eighty sections behind a camera
     * flying across the city, and the sections it had not reached showed LOD ground over
     * Minecraft's or none at all.
     */
    private static final int BUILD_THREADS = Math.max(1, Integer.getInteger("rtxremix.lod.buildThreads", 3));
    private static final int MAX_BUILDS_IN_FLIGHT = 2 * BUILD_THREADS;
    private static final int MAX_EVENTS_PER_FRAME = 4096;
    /** Frames between clips while columns keep changing, so sections near loading chunks finish. */
    private static final int CLIP_INTERVAL_FRAMES = 4;
    /** Frames between settling what the budget draws once every build is in. */
    private static final int SETTLE_INTERVAL_FRAMES = 20;
    /**
     * Mesh data the LOD terrain may hold, a sixteenth of the video memory and at most 2 GiB.
     * Remix's buffers and acceleration structures take about twice the mesh data: the 2 GiB a
     * 32 GB card affords held 4.3 GB of it there, more than an 8 GB card has to spare.
     */
    private static final long MAX_INSTALLED_BYTES = 2L << 30;
    private static final long MIN_INSTALLED_BYTES = 256L << 20;
    private static final InstanceInfoBlendEXT BLEND = InstanceInfoBlendEXT.textureTimesVertexColor();
    /** Frames a hidden section may linger while the sections replacing it are built. */
    private static final int MAX_LINGER_FRAMES = 600;

    private record BuildResult(LodSection section, int serial, int epoch, long signature,
                               LodMeshBuilder.Meshes meshes, Throwable failure) {}

    private final ExecutorService builder = Executors.newFixedThreadPool(BUILD_THREADS, runnable -> {
        Thread thread = new Thread(runnable, "RTX LOD Mesh Builder");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    private final ConcurrentLinkedQueue<BuildResult> completed = new ConcurrentLinkedQueue<>();
    private final TerrainNativeCallStats nativeCalls = new TerrainNativeCallStats();
    private final TerrainAssetRetirementQueue retirement =
            new TerrainAssetRetirementQueue(nativeCalls);
    private final List<LodSection> live = new ArrayList<>();
    private final ArrayDeque<LodSection> buildQueue = new ArrayDeque<>();
    private final List<LodSection> awaited = new ArrayList<>();
    private final List<LodSection> lingering = new ArrayList<>();
    private final List<LodSection> held = new ArrayList<>();
    private final PerformanceTimer timer;
    private final int cntAwaited;
    private final int cntLingering;
    private final int cntHeld;
    private final int cntBuildQueue;
    private final int cntBuildsInFlight;
    private final int cntGeometryBytes;
    private final int cntMeshBytes;
    private final int cntAtlasTiles;
    private final int cntAtlasBytes;
    private final int cntInstalledSurfaces;
    private final int cntRetireQueue;
    private final int cntRetireBytes;
    private final int cntGeometryPublications;
    private final int cntGeometryCopyBytes;
    private final int cntPendingGeometryReplaced;
    private final int cntDhBuildsAdmitted;
    private final int cntDhBuildsDenied;
    private final int cntDhBuildsInFlight;
    private final int cntBuildRequests;
    private final int cntBuildStarts;
    private final int cntBuildCompletes;
    private final int cntBuildDiscards;
    private final int cntBuildFailures;
    private final int cntMaterialChecks;
    private final int cntMaterialTileScans;
    private final int cntMaterialDeferrals;
    private final int cntWaterRecuts;
    private final int cntClipColumnTests;
    private final int cntMeshesCreated;
    private final int cntInstallBytes;
    private final int cntInstancesAdded;
    private final int cntInstancesRemoved;
    private final int cntMeshesDestroyed;
    private final int cntAtlasTilesCreated;
    private final int cntAtlasTilesUpdated;

    private boolean enabled = true;
    private int frame;
    private boolean capturing;
    /** Whether Remix draws the world, so the LOD mod draws nothing, captured or not. */
    private boolean remixDraws;
    private int epoch;
    private int buildsInFlight;
    private long geometryBytes;
    private long installedSurfaces;
    private long buildRequests;
    private long buildStarts;
    private long buildCompletes;
    private long buildDiscards;
    private long buildFailures;
    private long materialChecks;
    private long materialTileScans;
    private long materialDeferrals;
    private long waterRecuts;
    private long clipColumnTests;
    /**
     * The mesh data installed and the radius past which no section is drawn, pulled in from
     * infinity when the budget fills so that it is spent on the ground nearest the camera.
     */
    private final LodBudget budget = new LodBudget(MAX_INSTALLED_BYTES);
    private boolean budgetWarned;
    private int settleFrame;
    private long settledState = -1;
    /** Sections that have gone to sleep or woken, which changes what the budget has to draw. */
    private int sleepChanges;
    private int settledCenterX;
    private int settledCenterZ;
    private double cameraX;
    private double cameraZ;
    private final List<LodSection> farthest = new ArrayList<>();
    private final Comparator<LodSection> fartherFirst =
            Comparator.comparingDouble(this::distance).reversed();
    private final List<LodSection> budgeted = new ArrayList<>();
    private final Comparator<LodSection> nearerFirst = Comparator.comparingDouble(this::distance);
    private double[] budgetedDistances = new double[256];
    private long[] budgetedBytes = new long[256];
    private LodMeshBuilder.Clip clip = LodMeshBuilder.Clip.NONE;
    private long clipGeneration = -1;
    private int clipFrame;
    private int clipCenterX = Integer.MIN_VALUE;
    private int clipCenterZ = Integer.MIN_VALUE;
    /** How many of the terrain's publications the clip has taken in. */
    private long clipPublished;
    private final int[] publishedX = new int[ColumnPublicationOrchestrator.RECENT_PUBLISHED];
    private final int[] publishedZ = new int[ColumnPublicationOrchestrator.RECENT_PUBLISHED];
    /** The terrain {@link #updateClip} reads, behind a predicate made once. */
    private ChunkManager clipTerrain;
    private ClientLevel clipLevel;
    private final LodMeshBuilder.ChunkTest columnDrawn = this::isColumnDrawn;
    private final LodMaterialPalette materials = new LodMaterialPalette();

    public LodTerrain(PerformanceTimer timer) {
        this.timer = timer;
        cntAwaited = timer.registerCounter("Lod.Awaited");
        cntLingering = timer.registerCounter("Lod.Lingering");
        cntHeld = timer.registerCounter("Lod.Held");
        cntBuildQueue = timer.registerCounter("Lod.BuildQueue");
        cntBuildsInFlight = timer.registerCounter("Lod.BuildsInFlight");
        cntGeometryBytes = timer.registerCounter("Lod.GeometryBytes");
        cntMeshBytes = timer.registerCounter("Lod.MeshBytes");
        cntAtlasTiles = timer.registerCounter("Lod.AtlasTiles");
        cntAtlasBytes = timer.registerCounter("Lod.AtlasBytes");
        cntInstalledSurfaces = timer.registerCounter("Lod.InstalledSurfaces");
        cntRetireQueue = timer.registerCounter("Lod.RetireQueue");
        cntRetireBytes = timer.registerCounter("Lod.RetireBytes");
        cntGeometryPublications = timer.registerCounter("Lod.GeometryPublications");
        cntGeometryCopyBytes = timer.registerCounter("Lod.GeometryCopyBytes");
        cntPendingGeometryReplaced = timer.registerCounter("Lod.PendingGeometryReplaced");
        cntDhBuildsAdmitted = timer.registerCounter("Lod.DhBuildsAdmitted");
        cntDhBuildsDenied = timer.registerCounter("Lod.DhBuildsDenied");
        cntDhBuildsInFlight = timer.registerCounter("Lod.DhBuildsInFlight");
        cntBuildRequests = timer.registerCounter("Lod.BuildRequests");
        cntBuildStarts = timer.registerCounter("Lod.BuildStarts");
        cntBuildCompletes = timer.registerCounter("Lod.BuildCompletes");
        cntBuildDiscards = timer.registerCounter("Lod.BuildDiscards");
        cntBuildFailures = timer.registerCounter("Lod.BuildFailures");
        cntMaterialChecks = timer.registerCounter("Lod.MaterialChecks");
        cntMaterialTileScans = timer.registerCounter("Lod.MaterialTileScans");
        cntMaterialDeferrals = timer.registerCounter("Lod.MaterialDeferrals");
        cntWaterRecuts = timer.registerCounter("Lod.WaterRecuts");
        cntClipColumnTests = timer.registerCounter("Lod.ClipColumnTests");
        cntMeshesCreated = timer.registerCounter("Lod.MeshesCreated");
        cntInstallBytes = timer.registerCounter("Lod.InstallBytes");
        cntInstancesAdded = timer.registerCounter("Lod.InstancesAdded");
        cntInstancesRemoved = timer.registerCounter("Lod.InstancesRemoved");
        cntMeshesDestroyed = timer.registerCounter("Lod.MeshesDestroyed");
        cntAtlasTilesCreated = timer.registerCounter("Lod.AtlasTilesCreated");
        cntAtlasTilesUpdated = timer.registerCounter("Lod.AtlasTilesUpdated");
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** Radius of the LOD terrain being drawn, in blocks, or 0 when there is none. */
    public float radiusBlocks() {
        return capturing ? (float) Math.min(DistantHorizonsCompat.lodRadiusChunks() * 16.0, budget.radius()) : 0f;
    }

    /**
     * Render thread, once per frame. {@code cameraX} and {@code cameraZ} are the
     * camera's world position; {@code active} is whether Remix draws the world
     * this frame. While it is false the LOD mod draws for itself; while it is
     * true the LOD mod draws nothing, whether or not its terrain is captured,
     * since what it drew would lie over the path traced frame.
     */
    public void update(RemixAPI api, double cameraX, double cameraZ, BlockTextureManager textures,
                       boolean active, ChunkManager terrain) {
        nativeCalls.beginFrame();
        boolean present = DistantHorizonsMixinPlugin.active();
        boolean wanted = present && enabled && active && terrain != null;
        boolean handover = present && active != remixDraws;
        if (handover) remixDraws = active;
        if (wanted != capturing) {
            setCapturing(wanted);
        }
        LodBuildAdmission.beginFrame(capturing);
        if (present) {
            // Also advances delayed DH API setup and asynchronous renderer-override transitions.
            DistantHorizonsCompat.set(remixDraws, capturing);
            updateAtlas(api);
        }
        boolean eventsPending = drainEvents(api);
        RemixMaterial water = textures != null ? textures.getWaterSurfaceMaterial() : null;
        // Also frees what finishes after a stop: a stop makes every build stale.
        installBuilds(api, water);
        if (!capturing) {
            recordCounters();
            return;
        }

        frame++;
        this.cameraX = cameraX;
        this.cameraZ = cameraZ;
        resolveSwaps(api, eventsPending);
        updateClip(terrain, api, water);
        startBuilds(water);
        settleBudget();
        retirement.drainFrame();
        recordCounters();
    }

    private void recordCounters() {
        timer.count(cntAwaited, awaited.size());
        timer.count(cntLingering, lingering.size());
        timer.count(cntHeld, held.size());
        timer.count(cntBuildQueue, buildQueue.size());
        timer.count(cntBuildsInFlight, buildsInFlight);
        timer.count(cntGeometryBytes, geometryBytes);
        timer.count(cntMeshBytes, budget.installed());
        timer.count(cntAtlasTiles, materials.tileCount());
        timer.count(cntAtlasBytes, materials.textureBytes());
        timer.count(cntInstalledSurfaces, installedSurfaces);
        timer.count(cntRetireQueue, retirement.pendingRetirements());
        timer.count(cntRetireBytes, retirement.pendingRetirementBytes());
        timer.count(cntGeometryPublications, LodSection.drainGeometryPublications());
        timer.count(cntGeometryCopyBytes, LodSection.drainGeometryCopyBytes());
        timer.count(cntPendingGeometryReplaced, LodSection.drainPendingGeometryReplaced());
        timer.count(cntDhBuildsAdmitted, LodBuildAdmission.drainAdmitted());
        timer.count(cntDhBuildsDenied, LodBuildAdmission.drainDenied());
        timer.count(cntDhBuildsInFlight, LodBuildAdmission.inFlight());
        timer.count(cntBuildRequests, buildRequests);
        timer.count(cntBuildStarts, buildStarts);
        timer.count(cntBuildCompletes, buildCompletes);
        timer.count(cntBuildDiscards, buildDiscards);
        timer.count(cntBuildFailures, buildFailures);
        timer.count(cntMaterialChecks, materialChecks);
        timer.count(cntMaterialTileScans, materialTileScans);
        timer.count(cntMaterialDeferrals, materialDeferrals);
        timer.count(cntWaterRecuts, waterRecuts);
        timer.count(cntClipColumnTests, clipColumnTests);
        timer.count(cntMeshesCreated, nativeCalls.pagesInstalled());
        timer.count(cntInstallBytes, nativeCalls.installBytes());
        timer.count(cntInstancesAdded, nativeCalls.instancesAdded());
        timer.count(cntInstancesRemoved, nativeCalls.instancesRemoved());
        timer.count(cntMeshesDestroyed, nativeCalls.meshesDestroyed());
        timer.count(cntAtlasTilesCreated, materials.drainCreatedTiles());
        timer.count(cntAtlasTilesUpdated, materials.drainUpdatedTiles());

        buildRequests = 0;
        buildStarts = 0;
        buildCompletes = 0;
        buildDiscards = 0;
        buildFailures = 0;
        materialChecks = 0;
        materialTileScans = 0;
        materialDeferrals = 0;
        waterRecuts = 0;
        clipColumnTests = 0;
    }

    /** Render thread. Publishes DH's changed 16x16 ratio tiles without rebuilding live meshes. */
    private void updateAtlas(RemixAPI api) {
        DistantHorizonsCompat.AtlasSnapshot snapshot =
                DistantHorizonsCompat.atlasSnapshotAfter(materials.generation());
        if (snapshot == null) return;
        try {
            if (materials.hasAtlas() && !materials.matchesLayout(snapshot.width(), snapshot.height())) {
                // Bounds are normalized by atlas dimensions. Drop every old mesh before replacing
                // the materials, then rebuild retained geometry against the new layout.
                clear();
            }
            materials.apply(api, snapshot);
        } catch (RuntimeException failure) {
            LOGGER.error("Failed to publish the Distant Horizons block texture atlas", failure);
        }
    }

    /**
     * Drops every Remix object before materials are rebuilt, keeping the copied
     * geometry so each section reinstalls with the new materials.
     */
    public void clear() {
        epoch++;
        dropSwaps();
        budget.liftRadius();
        clipGeneration = -1;
        for (LodSection section : live) {
            if (section.asleep || !section.enabled) {
                // What lingered is no longer drawn either.
                sleep(section);
                continue;
            }
            retireInstance(section);
            section.installed = false;
            section.starved = false;
            section.clipSignature = 0;
            section.waterSignature = 0;
            requestBuild(section);
            setSwap(section, LodSwap.AWAITED);
        }
        retirement.clear();
        materials.destroy();
    }

    /** Drops everything when the world goes; the next world's sections arrive afresh. */
    public void reset() {
        if (capturing) setCapturing(false);
    }

    public void destroy() {
        reset();
        builder.shutdownNow();
        materials.destroy();
    }

    private void setCapturing(boolean on) {
        capturing = on;
        LodSection.capturing = on;
        if (on) {
            budget.setMax(installBudget());
            budgetWarned = false;
        }
        if (!on) {
            epoch++;
            dropSwaps();
            for (LodSection section : live) {
                retireInstance(section);
                releaseGeometry(section);
                section.installed = false;
                section.asleep = false;
                section.liveIndex = -1;
                section.inBuildQueue = false;
            }
            live.clear();
            buildQueue.clear();
            budget.reset();
            // Nothing drains the queue while stopped, so the scene must lose them now.
            retirement.clear();
        }
        LOGGER.info("LOD terrain capture {}", on ? "started" : "stopped");
        // Starting asks the mod to rebuild every section so the copies arrive;
        // stopping hands it back its own shading, and its drawing once Remix
        // no longer draws the world.
        DistantHorizonsCompat.set(remixDraws, on);
    }

    /** Render thread. The mesh budget for this card's video memory, or the most without NVIDIA's query. */
    private static long installBudget() {
        if (!GL.getCapabilities().GL_NVX_gpu_memory_info) return MAX_INSTALLED_BYTES;
        long videoMemory = (long) GL11C.glGetInteger(NVXGPUMemoryInfo.GL_GPU_MEMORY_INFO_DEDICATED_VIDMEM_NVX) << 10;
        return Math.clamp(videoMemory / 16, MIN_INSTALLED_BYTES, MAX_INSTALLED_BYTES);
    }

    /** Whether events are left for the next frame. */
    private boolean drainEvents(RemixAPI api) {
        for (int i = 0; i < MAX_EVENTS_PER_FRAME; i++) {
            LodSection section = LodSection.pollDirty();
            if (section == null) return false;

            LodGeometry geometry = section.takePending();
            if (section.closed || !capturing) {
                if (geometry != null) geometry.release();
                if (section.liveIndex >= 0) forget(section);
                continue;
            }
            if (geometry != null) {
                releaseGeometry(section);
                section.geometry = geometry;
                geometryBytes += geometry.bytes();
                if (section.liveIndex < 0) {
                    section.liveIndex = live.size();
                    live.add(section);
                }
            }
            if (section.liveIndex >= 0) {
                applyVisibility(section, api);
                if (geometry != null && !section.asleep) requestBuild(section);
            }
        }
        return true;
    }

    private void forget(LodSection section) {
        // A closed section keeps its instance while it lingers, and gives it up when the swap ends.
        if (section.shown && section.hasMesh()) {
            setSwap(section, LodSwap.LINGERING);
        } else {
            setSwap(section, LodSwap.NONE);
            retireInstance(section);
        }
        releaseGeometry(section);
        int index = section.liveIndex;
        LodSection last = live.remove(live.size() - 1);
        if (last != section) {
            live.set(index, last);
            last.liveIndex = index;
        }
        section.liveIndex = -1;
        // A queued build for it is skipped when it reaches the front.
        section.serial++;
    }

    private void applyVisibility(LodSection section, RemixAPI api) {
        switch (LodSwap.onVisibility(section)) {
            case KEEP -> setSwap(section, LodSwap.NONE);
            case AWAIT -> {
                if (section.asleep) {
                    section.asleep = false;
                    sleepChanges++;
                    // First: the sections it replaces stay drawn in its place until it is in.
                    requestBuild(section, true);
                }
                setSwap(section, LodSwap.AWAITED);
            }
            case SHOW -> {
                if (overlapsAny(section, lingering)) {
                    setSwap(section, LodSwap.HELD);
                    setShown(section, false, api);
                } else {
                    setSwap(section, LodSwap.NONE);
                    setShown(section, true, api);
                }
            }
            // Every hidden section lingers until the frame's events are in, since the mod may
            // hide it before it shows the sections replacing it.
            case LINGER -> setSwap(section, LodSwap.LINGERING);
            case SLEEP -> {
                setSwap(section, LodSwap.NONE);
                sleep(section, api);
            }
        }
    }

    /**
     * Gives up the mesh of a section the mod hides, once nothing draws it. Hidden first: a
     * retired instance leaves the scene some frames later, and until then it would be drawn
     * over the sections that replaced it.
     */
    private void sleep(LodSection section, RemixAPI api) {
        setShown(section, false, api);
        sleep(section);
    }

    private void sleep(LodSection section) {
        retireInstance(section);
        section.installed = false;
        section.starved = false;
        if (!section.asleep) {
            section.asleep = true;
            sleepChanges++;
        }
    }

    /**
     * Ends the swaps whose awaited sections are all installed, or that have lingered too long.
     * {@code eventsPending} is whether the frame left events for the next, which may show what
     * replaces a lingering section.
     */
    private void resolveSwaps(RemixAPI api, boolean eventsPending) {
        // Backwards, since ending one moves the last of its list into its place.
        for (int i = lingering.size() - 1; i >= 0; i--) {
            LodSection section = lingering.get(i);
            // A lingering mesh clipped for where the camera was lies over Minecraft's terrain.
            if (frame - section.lingerSince < MAX_LINGER_FRAMES && !overlapsTerrain(section)
                    && (eventsPending || overlapsAny(section, awaited))) continue;
            setSwap(section, LodSwap.NONE);
            if (section.liveIndex < 0) {
                retireInstance(section);
            } else if (!section.enabled) {
                sleep(section, api);
            }
            // Shown again by a change not yet picked up, which finds it still drawn.
        }
        for (int i = held.size() - 1; i >= 0; i--) {
            LodSection section = held.get(i);
            if (overlapsAny(section, lingering)) continue;
            setSwap(section, LodSwap.NONE);
            setShown(section, section.enabled, api);
        }
    }

    /** Ends every swap, giving up the instances of closed sections that lingered. */
    private void dropSwaps() {
        for (int i = lingering.size() - 1; i >= 0; i--) {
            LodSection section = lingering.get(i);
            setSwap(section, LodSwap.NONE);
            if (section.liveIndex < 0) retireInstance(section);
        }
        while (!awaited.isEmpty()) setSwap(awaited.get(awaited.size() - 1), LodSwap.NONE);
        while (!held.isEmpty()) setSwap(held.get(held.size() - 1), LodSwap.NONE);
    }

    private void setSwap(LodSection section, byte state) {
        if (section.swap == state) return;
        List<LodSection> from = swapList(section.swap);
        if (from != null) {
            LodSection last = from.remove(from.size() - 1);
            if (last != section) {
                from.set(section.swapIndex, last);
                last.swapIndex = section.swapIndex;
            }
            section.swapIndex = -1;
        }
        List<LodSection> to = swapList(state);
        if (to != null) {
            section.swapIndex = to.size();
            to.add(section);
        }
        section.swap = state;
        if (state == LodSwap.LINGERING) section.lingerSince = frame;
    }

    private List<LodSection> swapList(byte state) {
        return switch (state) {
            case LodSwap.AWAITED -> awaited;
            case LodSwap.LINGERING -> lingering;
            case LodSwap.HELD -> held;
            default -> null;
        };
    }

    private static boolean overlapsAny(LodSection section, List<LodSection> others) {
        for (int i = 0; i < others.size(); i++) {
            LodSection other = others.get(i);
            if (section.minX < other.minX + other.width && other.minX < section.minX + section.width
                    && section.minZ < other.minZ + other.width && other.minZ < section.minZ + section.width) {
                return true;
            }
        }
        return false;
    }

    private static void setShown(LodSection section, boolean shown, RemixAPI api) {
        if (!section.hasMesh() || section.shown == shown) return;
        setShown(section.instance, shown, api);
        setShown(section.waterInstance, shown, api);
        section.shown = shown;
    }

    private static void setShown(RemixInstance instance, boolean shown, RemixAPI api) {
        if (instance == null) return;
        instance.setCategoryFlags(shown ? 0 : InstanceCategoryBit.HIDDEN);
        instance.drawFast(api);
    }

    /**
     * Follows the columns Minecraft's terrain draws. The whole clip is made again on any change,
     * every few frames while chunks load: sections whose share of the columns changed are
     * rebuilt first, and those wholly drawn give way at once. Between those, the columns
     * published this frame join the clip and the water over them is cut away now.
     */
    private void updateClip(ChunkManager terrain, RemixAPI api, RemixMaterial water) {
        int centerX = ((int) Math.floor(cameraX)) >> 4;
        int centerZ = ((int) Math.floor(cameraZ)) >> 4;
        long generation = terrain.drawnGeneration();
        long published = terrain.publishedCount();
        boolean moved = centerX != clipCenterX || centerZ != clipCenterZ;
        boolean whole = moved || (generation != clipGeneration && frame - clipFrame >= CLIP_INTERVAL_FRAMES);
        if (!whole && published == clipPublished) return;
        // Further behind than the terrain remembers, as after a stop: start over.
        long unseen = published - clipPublished;
        whole |= unseen < 0 || unseen > ColumnPublicationOrchestrator.RECENT_PUBLISHED;

        clipTerrain = terrain;
        clipLevel = Minecraft.getInstance().level;
        LodMeshBuilder.Clip previous = clip;
        if (whole) {
            clipGeneration = generation;
            clipFrame = frame;
            clipCenterX = centerX;
            clipCenterZ = centerZ;
            // Minecraft draws no chunk past its render distance, give or take one.
            clip = LodMeshBuilder.Clip.of(centerX, centerZ, ClientViewDistance.chunks() + 2, columnDrawn);
        } else {
            clip = withPublished(terrain, published);
        }
        clipPublished = published;
        clipTerrain = null;
        clipLevel = null;
        if (moved) revisitStarved();
        if (!whole && clip == previous) return;

        for (LodSection section : live) {
            // Built against the clip there is when the mod shows it.
            if (section.asleep) continue;
            long signature = clip.signature(section.minX, section.minZ, section.width);
            boolean groundStale = signature != section.clipSignature;
            if (!groundStale && signature == section.waterSignature) continue;
            if (groundStale && clip.covers(section.minX, section.minZ, section.width)) {
                giveWayToTerrain(section, signature);
                continue;
            }
            if (signature != section.waterSignature) recutWater(section, signature, api, water);
            // The ground meets Minecraft's terrain, over it or short of it, until rebuilt.
            if (groundStale && whole) requestBuild(section, true);
        }
    }

    /** The clip with the columns published since it was last brought up to date that are now drawn. */
    private LodMeshBuilder.Clip withPublished(ChunkManager terrain, long published) {
        int count = 0;
        for (long index = clipPublished; index < published; index++) {
            long column = terrain.publishedColumn(index);
            int cx = (int) (column >> 32);
            int cz = (int) column;
            if (!clip.contains(cx, cz) || clip.clips(cx, cz) || !isColumnDrawn(cx, cz)) continue;
            publishedX[count] = cx;
            publishedZ[count] = cz;
            count++;
        }
        return count == 0 ? clip : clip.with(publishedX, publishedZ, count);
    }

    /**
     * Cuts a section's water to the clip, here and now rather than on a builder thread. Remix
     * takes each water surface a ray crosses as the other side of the water, so LOD water left
     * under a chunk Minecraft's terrain has begun to draw cancels that chunk's water, and for
     * the frames a rebuild takes the chunk showed its bed through clear water. The ground
     * beneath can wait: Minecraft's covers it.
     */
    private void recutWater(LodSection section, long signature, RemixAPI api, RemixMaterial water) {
        waterRecuts++;
        section.waterSignature = signature;
        if (section.waterInstance == null || section.geometry == null || water == null) return;
        RemixMesh mesh = LodMeshBuilder.buildWater(section.geometry, clip, section.minX, section.minZ, water);
        boolean visible = section.shown;
        retireWater(section, api);
        if (mesh != null) placeWater(section, mesh, visible, api);
    }

    private void placeWater(LodSection section, RemixMesh mesh, boolean visible, RemixAPI api) {
        long bytes = mesh.estimatedNativeBytes();
        RemixInstance instance = place(section, mesh, visible, api);
        if (instance == null) return;
        section.waterInstance = instance;
        section.waterBytes = bytes;
        section.waterSurfaces = mesh.surfaceCount();
        section.installedBytes += bytes;
        installedSurfaces += section.waterSurfaces;
        section.shown = visible;
        budget.added(bytes);
    }

    /**
     * Hidden first: a retired instance leaves the scene some frames later, and until then it
     * would lie under the water that replaces it, each cancelling the other.
     */
    private void retireWater(LodSection section, RemixAPI api) {
        if (section.waterInstance == null) return;
        setShown(section.waterInstance, false, api);
        retirement.retire(section.waterInstance);
        budget.removed(section.waterBytes);
        section.installedBytes -= section.waterBytes;
        installedSurfaces -= section.waterSurfaces;
        section.waterBytes = 0;
        section.waterSurfaces = 0;
        section.waterInstance = null;
        if (section.instance == null) section.shown = false;
    }

    /**
     * Drops a section wholly where Minecraft's own terrain is drawn, whose mesh would be empty:
     * the old one lay over that terrain as a dark or bright square until a rebuild came round
     * the queue.
     */
    /**
     * Whether Minecraft's terrain is drawn in a chunk column up to its highest section that
     * holds a block, so LOD terrain can give way there. A column published with its caves and
     * without the ground above them would leave a pit. The heightmap is no measure of that: a
     * world edited without updating it keeps a surface far above its blocks.
     */
    private boolean isColumnDrawn(int cx, int cz) {
        clipColumnTests++;
        if (clipLevel == null || !clipTerrain.isColumnPublished(cx, cz)) return false;
        LevelChunk chunk = clipLevel.getChunkSource().getChunk(cx, cz, false);
        if (chunk == null) return false;
        LevelChunkSection[] sections = chunk.getSections();
        for (int i = sections.length - 1; i >= 0; i--) {
            if (!sections[i].hasOnlyAir()) {
                return clipTerrain.publishedTopSectionY(cx, cz) >= chunk.getSectionYFromSectionIndex(i);
            }
        }
        return true;
    }

    private void giveWayToTerrain(LodSection section, long signature) {
        section.serial++;
        setSwap(section, LodSwap.NONE);
        if (!section.enabled) {
            // It lingered, and is no longer drawn.
            sleep(section);
            return;
        }
        section.clipSignature = signature;
        section.waterSignature = signature;
        section.installed = true;
        retireInstance(section);
    }

    private void requestBuild(LodSection section) {
        requestBuild(section, false);
    }

    private void requestBuild(LodSection section, boolean first) {
        buildRequests++;
        section.serial++;
        if (section.inBuildQueue) {
            if (!first || !buildQueue.remove(section)) return;
        }
        section.inBuildQueue = true;
        if (first) {
            buildQueue.addFirst(section);
        } else {
            buildQueue.add(section);
        }
    }

    /** Once the camera has moved a chunk, builds the starved sections now within the budget's radius. */
    private void revisitStarved() {
        for (LodSection section : live) {
            if (section.starved && budget.draws(distance(section))) {
                section.starved = false;
                requestBuild(section);
            }
        }
    }

    /**
     * Once every build is in, settles what the budget draws: the sections that fit, nearest
     * first, and no others, so the radius an eviction pulled in comes back to what the budget
     * holds whatever order the sections arrived in. A section never built is taken to be the
     * size of the average one drawn; if it proves larger its install makes room or starves it
     * again, now with its size known.
     */
    private void settleBudget() {
        if (budget.radius() == Double.POSITIVE_INFINITY) return;
        if (frame - settleFrame < SETTLE_INTERVAL_FRAMES) return;
        if (!buildQueue.isEmpty() || buildsInFlight > 0) return;
        settleFrame = frame;
        // Nothing to settle again until a mesh, a section or the camera's chunk changes.
        long state = (budget.installed() * 31 + live.size()) * 31 + sleepChanges;
        if (state == settledState && clipCenterX == settledCenterX && clipCenterZ == settledCenterZ) return;

        budgeted.clear();
        int instances = 0;
        for (LodSection section : live) {
            if (section.hasMesh()) instances++;
            if (section.hasMesh() || section.starved) budgeted.add(section);
        }
        budgeted.sort(nearerFirst);
        int count = budgeted.size();
        if (budgetedDistances.length < count) {
            budgetedDistances = new double[count * 2];
            budgetedBytes = new long[count * 2];
        }
        long typical = instances > 0 ? budget.installed() / instances : 0;
        for (int i = 0; i < count; i++) {
            LodSection section = budgeted.get(i);
            budgetedDistances[i] = distance(section);
            budgetedBytes[i] = section.hasMesh() ? section.installedBytes
                    : section.meshBytes > 0 ? section.meshBytes : typical;
        }
        int drawn = budget.settle(budgetedDistances, budgetedBytes, count);
        boolean readmitted = false;
        for (int i = 0; i < drawn; i++) {
            LodSection section = budgeted.get(i);
            if (!section.starved) continue;
            section.starved = false;
            requestBuild(section);
            readmitted = true;
        }
        for (int i = drawn; i < count; i++) {
            LodSection section = budgeted.get(i);
            if (section.hasMesh()) evict(section);
        }
        budgeted.clear();
        if (readmitted) return;
        settledState = state;
        settledCenterX = clipCenterX;
        settledCenterZ = clipCenterZ;
        if (drawn < count && !budgetWarned) {
            budgetWarned = true;
            LOGGER.info("LOD terrain filled its {} MiB budget; drawing it to {} blocks",
                    budget.max() >> 20, Math.round(budget.radius()));
        }
    }

    /** Blocks across the ground from the camera to the nearest edge of a section. */
    private double distance(LodSection section) {
        double dx = Math.max(0.0, Math.max(section.minX - cameraX, cameraX - (section.minX + section.width)));
        double dz = Math.max(0.0, Math.max(section.minZ - cameraZ, cameraZ - (section.minZ + section.width)));
        return Math.sqrt(dx * dx + dz * dz);
    }

    /**
     * Gives up installed sections farther than {@code distance}, farthest first, until
     * {@code bytes} more fit with a tenth of the budget to spare, and draws none from the
     * nearest given up outward; returns whether they fit. The mod's own range far outruns the
     * budget, and sections installed in arrival order filled it with distant ground, so the
     * ground near the camera, rebuilt as it moves, found no room and left a ring of holes.
     */
    private boolean makeRoom(double distance, long bytes) {
        farthest.clear();
        for (LodSection section : live) {
            if (section.hasMesh() && distance(section) > distance) farthest.add(section);
        }
        farthest.sort(fartherFirst);
        long target = budget.evictionTarget();
        for (int i = 0; i < farthest.size() && budget.installed() + bytes > target; i++) {
            LodSection section = farthest.get(i);
            budget.evicted(distance(section));
            evict(section);
        }
        farthest.clear();
        return budget.fits(bytes);
    }

    /** Gives up a section's mesh for want of room: starved if the mod draws it, asleep if it lingered. */
    private void evict(LodSection section) {
        boolean lingered = section.swap == LodSwap.LINGERING;
        setSwap(section, LodSwap.NONE);
        if (lingered) {
            sleep(section);
        } else {
            retireInstance(section);
            section.starved = true;
        }
    }

    /** Whether a section's mesh still holds chunks the clip now gives to Minecraft's terrain. */
    private boolean overlapsTerrain(LodSection section) {
        return clip.intersects(section.minX, section.minZ, section.width)
                && clip.signature(section.minX, section.minZ, section.width) != section.clipSignature;
    }

    private void startBuilds(RemixMaterial water) {
        if (buildQueue.isEmpty() || buildsInFlight >= MAX_BUILDS_IN_FLIGHT) return;
        if (!materials.ready()) return;

        int candidates = buildQueue.size();
        while (buildsInFlight < MAX_BUILDS_IN_FLIGHT && !buildQueue.isEmpty() && candidates-- > 0) {
            LodSection section = buildQueue.poll();
            if (section.liveIndex < 0 || section.geometry == null || section.asleep) {
                section.inBuildQueue = false;
                continue;
            }
            materialChecks++;
            materialTileScans += section.geometry.materialTileCount();
            if (!section.geometry.materialsReady(materials)) {
                materialDeferrals++;
                buildQueue.add(section);
                continue;
            }
            section.inBuildQueue = false;
            if (!budget.draws(distance(section))) {
                starve(section);
                continue;
            }

            LodGeometry geometry = section.geometry;
            geometry.retain();
            LodMeshBuilder.Clip buildClip = clip;
            int serial = section.serial;
            int buildEpoch = epoch;
            long signature = buildClip.signature(section.minX, section.minZ, section.width);
            buildsInFlight++;
            buildStarts++;
            builder.execute(() -> {
                LodMeshBuilder.Meshes meshes = LodMeshBuilder.Meshes.NONE;
                Throwable failure = null;
                try {
                    meshes = LodMeshBuilder.build(geometry, buildClip, section.minX, section.minZ,
                            materials, water);
                } catch (Throwable t) {
                    failure = t;
                } finally {
                    geometry.release();
                }
                completed.add(new BuildResult(section, serial, buildEpoch, signature, meshes, failure));
            });
        }
    }

    private void installBuilds(RemixAPI api, RemixMaterial water) {
        long deadline = System.nanoTime() + INSTALL_BUDGET_NS;
        BuildResult result;
        while ((result = completed.poll()) != null) {
            buildsInFlight--;
            buildCompletes++;
            LodSection section = result.section();
            if (result.failure() != null) {
                buildFailures++;
                LOGGER.error("LOD mesh build failed at {}, {}", section.minX, section.minZ, result.failure());
                continue;
            }
            // A build overtaken by a newer request still stands nearer the truth than what it
            // replaces, and the newer one follows from the queue; dropped, sections next to
            // chunks that kept loading never finished. One for a section since gone to sleep
            // is dropped: it is built again when the mod shows it.
            if (result.epoch() != epoch || section.liveIndex < 0 || section.asleep) {
                buildDiscards++;
                result.meshes().disposeData();
                continue;
            }
            // Built against a clip that has moved on. The clip may since have given the whole
            // section to Minecraft's terrain, which queues no rebuild, and the stale mesh stayed
            // over that terrain for good.
            long current = clip.signature(section.minX, section.minZ, section.width);
            if (result.signature() != current && clip.covers(section.minX, section.minZ, section.width)) {
                buildDiscards++;
                result.meshes().disposeData();
                giveWayToTerrain(section, current);
                continue;
            }
            install(section, result.meshes(), result.signature(), current, api, water);
            if (result.signature() != current) requestBuild(section, true);
            if (System.nanoTime() >= deadline) return;
        }
    }

    /** {@code current} is the signature of the clip there is now, which the build's may trail. */
    private void install(LodSection section, LodMeshBuilder.Meshes meshes, long signature, long current,
                         RemixAPI api, RemixMaterial water) {
        retireWater(section, api);
        retireInstance(section);
        section.clipSignature = signature;
        section.waterSignature = signature;
        // Even an empty or over-budget mesh ends the wait: nothing more will come to draw.
        section.installed = true;
        if (section.swap == LodSwap.AWAITED) setSwap(section, LodSwap.NONE);
        if (section.enabled && section.swap == LodSwap.NONE && overlapsAny(section, lingering)) {
            setSwap(section, LodSwap.HELD);
        }
        RemixMesh ground = meshes.ground();
        RemixMesh waterMesh = meshes.water();
        if (waterMesh != null && signature != current && water != null && section.geometry != null) {
            // The ground may trail the clip until its next build. The water may not.
            waterMesh.disposeData();
            waterMesh = LodMeshBuilder.buildWater(section.geometry, clip, section.minX, section.minZ, water);
            section.waterSignature = current;
        }
        if (ground == null && waterMesh == null) return;

        long bytes = (ground != null ? ground.estimatedNativeBytes() : 0)
                + (waterMesh != null ? waterMesh.estimatedNativeBytes() : 0);
        section.meshBytes = bytes;
        double distance = distance(section);
        boolean fits = budget.draws(distance) && (budget.fits(bytes) || makeRoom(distance, bytes));
        if (!fits) {
            // Nothing farther was left to give up for it, so the radius ends here.
            if (budget.draws(distance)) budget.evicted(distance);
            if (ground != null) ground.disposeData();
            if (waterMesh != null) waterMesh.disposeData();
            starve(section);
            return;
        }
        boolean visible = section.swap == LodSwap.LINGERING || (section.enabled && section.swap != LodSwap.HELD);
        if (ground != null) {
            long groundBytes = ground.estimatedNativeBytes();
            RemixInstance instance = place(section, ground, visible, api);
            if (instance != null) {
                section.instance = instance;
                section.groundSurfaces = ground.surfaceCount();
                section.installedBytes += groundBytes;
                installedSurfaces += section.groundSurfaces;
                section.shown = visible;
                budget.added(groundBytes);
            }
        }
        if (waterMesh != null) placeWater(section, waterMesh, visible, api);
    }

    /** Puts a mesh in the scene as an instance of a section, or disposes of it and returns null. */
    private RemixInstance place(LodSection section, RemixMesh mesh, boolean visible, RemixAPI api) {
        RemixInstance instance = null;
        try {
            RemixMeshStore.get().create(mesh);
            nativeCalls.pageCreated(mesh);
            Transform transform = Transform.identity();
            transform.setTranslation(section.minX, section.minY, section.minZ);
            instance = new RemixInstance(mesh)
                    .setTransform(transform)
                    .setCategoryFlags(visible ? 0 : InstanceCategoryBit.HIDDEN)
                    .setBlendExt(BLEND)
                    .setDoubleSided(true);
            RemixInstanceStore.get().create(instance);
            nativeCalls.instanceAdded();
            instance.drawFast(api);
            return instance;
        } catch (RuntimeException e) {
            LOGGER.error("LOD terrain install failed at {}, {}", section.minX, section.minZ, e);
            if (instance != null) {
                retirement.retire(instance);
            } else if (!mesh.isDeleted()) {
                retirement.retire(mesh);
            }
            mesh.disposeData();
            return null;
        }
    }

    /** Leaves a section unbuilt past the budget's radius, with nothing for its swap to wait on. */
    private void starve(LodSection section) {
        section.starved = true;
        section.installed = true;
        if (section.swap == LodSwap.AWAITED) setSwap(section, LodSwap.NONE);
    }

    private void retireInstance(LodSection section) {
        if (!section.hasMesh()) return;
        if (section.instance != null) retirement.retire(section.instance);
        if (section.waterInstance != null) retirement.retire(section.waterInstance);
        budget.removed(section.installedBytes);
        installedSurfaces -= section.groundSurfaces + section.waterSurfaces;
        section.instance = null;
        section.waterInstance = null;
        section.installedBytes = 0;
        section.waterBytes = 0;
        section.groundSurfaces = 0;
        section.waterSurfaces = 0;
        section.shown = false;
    }

    private void releaseGeometry(LodSection section) {
        if (section.geometry != null) {
            geometryBytes -= section.geometry.bytes();
            section.geometry.release();
            section.geometry = null;
        }
    }

}
