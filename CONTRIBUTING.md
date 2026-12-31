# Contributing to RTX Remix for Minecraft

This project is maintained by NVIDIA and released under the Apache License,
Version 2.0. Contributions are welcome.

## Which Repository

The renderer spans three layers across two repositories, so the first question
for any change is which repository it belongs in.

- Path tracing, denoising, upscaling, and the Remix C API itself live in
  [dxvk-remix](https://github.com/NVIDIAGameWorks/dxvk-remix).
- The Minecraft-agnostic Java facade, API types, marshalling, and JNI bridge
  are tracked here under `rtxremix-java/`. Gradle acquires missing runtimes
  from the package pins in `packman/remix-sdk.packman.xml`.
- Loader-neutral renderer behavior lives here under `renderer-core/`: native
  scene resources, frame ordering, terrain publication, and the entity,
  texture, particle, cloud, sky, and shared policy implementations.
- Version-specific Minecraft integration lives under
  `versions/<minecraft-version>/minecraft/`. Sibling loader modules contain
  only registration, event and Mixin signature adapters, and loader providers.
  New loader work intercepts Minecraft state, translates it into shared
  contracts, and delegates rather than owning another renderer. Minecraft
  1.21.1 currently declares Fabric, Forge, and NeoForge.

One checkout contains every supported Minecraft target. The root
`project-state.json` catalogs their support state, shared integration module,
and loaders. A version port adds or advances one `versions/<version>/` subtree
while continuing to use the canonical renderer.

Wrapper and mod changes belong in the same pull request. The pinned runtime is
built from an NVIDIA branch of dxvk-remix whose source is not public yet, so
runtime changes are made by the maintainers: propose one on the
[RTX Remix tracker](https://github.com/NVIDIAGameWorks/rtx-remix/issues), or as
a pull request to dxvk-remix where it applies there too. Once a matching
runtime is published, the SDK manifest, the copied header, the JNI bridge, the
Java facade, and the mod callers are updated together here. The copied header at
`rtxremix-java/native/include/remix_c.h` matches the pinned runtime build and
must not be edited in isolation or ahead of the published runtime package.

## Set Up

[Getting Started](docs/GETTING_STARTED.md) covers the prerequisites, how to
obtain and stage a Remix runtime, the first build, and the one-time Prism
Launcher sign-in each checkout needs before it can launch. The runtime is the
part that surprises people: the bridge is compiled against a specific Remix C
API version, and a runtime that predates it loads and then fails.

## Where To Start Reading

Read [Multi-Loader Architecture](docs/MULTI_LOADER_ARCHITECTURE.md) first for
the ownership boundary between the canonical renderer, shared Minecraft
integration, and loader adapters.

Start with `RendererFrameCoordinator` and `RendererScene` under
`renderer-core/`: they own captured-frame order and scene-resource lifecycle.
`MinecraftClientRuntime` then owns the shared client lifecycle and
`MinecraftRuntime` is the single state boundary used by capture hooks.
`MinecraftPlatform`, `MinecraftTerrainHooks`, `MinecraftParticleHooks`,
`MinecraftNetworking`, and `MinecraftMenus` are the narrow contracts loaders
install. Loader entrypoints should contain registration and translation only;
policy duplicated across them belongs in
`versions/<version>/minecraft/` instead.

Pure core tests belong under `renderer-core/test`, shared game-integration
tests under `versions/<version>/minecraft/test`, and tests of loader-only
wiring under that loader's test source tree.

From there, read by pipeline rather than by file. Packages are named for what
they own, so the package holding a problem is usually the package named after
it, and the class-level Javadoc in each one carries the design decisions that
are not obvious from the code. `AGENTS.md` in the repository root summarises
each pipeline in a paragraph and lists the invariants that hold them together.

## Rules That Bite

These are the mistakes that pass review by looking reasonable and then fail
intermittently, on someone else's machine, weeks later.

**Every Remix call belongs to the render thread.** Creating, updating, or
destroying a mesh, instance, texture, material, or light is a native call into
the runtime, and only the render thread may make one. Worker threads produce
CPU-side data and hand it over through bounded queues tagged with a generation
or epoch that the render thread validates before it publishes anything. A
worker that touches a handle directly works in testing and corrupts the scene
under load.

**Retained instances are mutate-then-submit.** Remix keeps a scene instance
until it is explicitly removed, so terrain and entity instances are submitted
where they are created or mutated, not re-submitted every frame. Any new
mutation of a retained instance must be followed immediately by a submit, or
the change never reaches the scene.

**A mixin that cancels vanilla work inherits its side effects.** Preserve the
net GL, fog, lightmap and framebuffer state the caller expects, not only the
entry calls. Never cancel `WorldRenderer.render()` itself: that traversal
hosts Remix's frame. See [Cancelling Vanilla Render Work](#cancelling-vanilla-render-work).

**Only mixins live in the mixin package.** Mixin reserves that package, and a
helper class placed there crashes world load. `MixinPackageBoundaryTest` fails
the build if an unconfigured class appears in it.

**Runtime file changes touch three places at once.** The per-architecture native
compile tasks, `setupRuntime`, and `package` must agree on what a runtime
payload contains, and `NativeExtractor` must agree with what `package` produced.
A change to any one of them without the others produces a JAR that installs a
broken game directory.

**The JNI shim has no game dependencies.** `rtxremix-java/` must never import
`net.minecraft`, `net.fabricmc`, `net.minecraftforge`, or `net.neoforged`;
`RemixJavaBoundaryTest` enforces the boundary. Java-side handles are raw
`long` values, not wrapper objects or JNA `Pointer`s, and the C API is reached
only through JNI, never a JNA interface table. Use direct `ByteBuffer`s
wherever the native method requires them, and document whether buffers must be
direct on every new JNI entry point.

**An API change crosses the whole boundary.** Keep `StructType.java` constants
in step with the copied header and native runtime. Update the header, JNI
bridge, Java facade and data types, SDK manifest, and affected mod callers
together. After rebasing parallel API additions, check for conflicting struct
type values; the exact coordination points are in
[Runtime And Java API Changes](AGENTS.md#runtime-and-java-api-changes).

## Code Standards

These are principles, not an exhaustive list. Extrapolate to the situation in
front of you.

Match the surrounding code. The Java facade uses four-space indentation and
the naming conventions in `rtxremix-java/src/com/nvidia/rtxremix/`.

### Comments

Each file should read as if it was always designed this way. Comments guide the
next developer; they do not narrate the development journey.

Remove:

- **Implementation backstories**: "we do this because the other day X happened",
  "added after we found a bug where Y".
- **Obvious narration**: "create the attribute", "loop through keys". If the
  code says it, the comment is noise.
- **Debugging breadcrumbs** and **trial-and-error reasoning**: "we tried X but
  it caused Y so we do Z".
- **Foreign internals**: details of another system in code that is agnostic of
  it.

Keep:

- **Non-obvious design decisions**, stated as what and why this design, not what
  happened to us.
- **Tricky invariants**: conditions that are easy to break by accident.
- **API contracts**: docstrings on public methods with args, returns, raises.

Prefer renaming a variable or function over explaining it, type hints over
comments about types, and a short comment on the *why* over any comment on the
*what*.

### Engineering

Every change should make the codebase better, not just make the problem go
away. If a solution needs a paragraph to justify why it is not a hack, it is a
hack.

Remove:

- **Fixes in the wrong layer**. Put the fix where the problem originates.
- **Tolerance inflation**: widening deltas or adding retries to hide flaky
  behavior. If a value is wrong, find out why.
- **Catch-all exception swallowing** to hide symptoms.
- **Excessive error and null handling**. If an error is expected, handle it. If
  it is unexpected, raise it.
- **God methods**. Break them into named steps; design for the reader, and for
  fewer indentation levels.
- **Leaky abstractions**: implementation details escaping into layers that
  should be agnostic of them.

Design for single responsibility (if describing it needs an "and", split it),
ownership (the component that creates a problem owns its fix), and a minimal
public surface.

Commit to the new code:

- **No legacy fallbacks.** If you replace a system, remove the old one. No
  `try: new_way() except: old_way()` shims.
- **No dead code**: commented-out blocks, unused imports, orphan functions kept
  "just in case". Version control is the safety net.
- **No multiple paths to the same result.** If two exist, one is wrong.
- **No half-migrations.** Rename every reference; remove the API you replaced.

Smell tests:

- "It works if I add a sleep" means broken data flow.
- "It works if I read from the widget instead of storage" means the two are out
  of sync.
- "It passes alone but fails with other tests" means shared mutable state.
- "I added a flag to skip this code path" raises the question of why that path
  runs at all.

New files need the SPDX header used throughout the tree:

```java
/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
```

PowerShell scripts must be ASCII or start with a UTF-8 BOM. Windows
PowerShell 5.1, used by `packaging/install.bat`, reads a BOM-less script using
the system ANSI code page. Typographic punctuation inside a string can then
cause parse errors pointing at unrelated lines. Use plain ASCII punctuation
for new script text and preserve the BOM on `packaging/installer.ps1`.

### Cancelling Vanilla Render Work

A `HEAD` cancel, `@Redirect`, or `@WrapOperation` that skips a render method
must leave the net state its caller expects. Stale GL state can slow
`Remix.Present` only on another driver, without an obvious visual failure.
Disassemble both ends of the target with `javap -p -c` before changing it.

At entry, look for callbacks, `RenderSystem` calls,
`LightmapTextureManager.enable()`, and `Framebuffer.beginWrite`.
`renderSky` calls its fog-setup `Runnable` immediately. At return, look for
cleanup: `ParticleManager.renderParticles` enables the lightmap and depth
test, then ends with `depthMask(true)`, `disableBlend()`, and lightmap disable.
Replay the net change, not just the entry. `renderLayer` pairs
`startDrawing()` with `endDrawing()`, so skipping it is state-neutral while
replaying only its entry would not be.

A pure read or early-return guard needs no replay. In Minecraft 1.21.1,
`renderClouds` returns for a dimension without cloud height, `renderWeather`
returns without rain, and `renderEntity` starts with position interpolation.
Check the pinned Minecraft version rather than treating these examples as
permanent contracts.

Cancel only draws that Remix replaces, such as terrain layers, particles and
clouds. Do not bypass the outer vanilla traversal: camera, frustum, matrices,
framebuffers, tick delta, in-place entity capture, section scheduling, and
`WorldRenderEvents` all come from it. Judge a cancellation by its injection
and state correctness, not only a frame-time delta. A GPU-bound run can hide a
real render-thread saving.

### Reading Vanilla Bytecode

Declared loaders compile shared Minecraft code against the target's official
names. For 1.21.1, Loom selects them in
`versions/1.21.1/fabric/build.gradle` and ForgeGradle configures them in
`versions/1.21.1/forge/build.gradle`. Run
`.\gradlew.bat :versions:1.21.1:fabric:genSources`
when readable vanilla sources are useful. For exact bytecode, inspect the
Minecraft 1.21.1 artifact used by the relevant Gradle configuration and verify
that class names such as
`net.minecraft.client.renderer.VertexConsumer` are Mojmap names. Do not reuse
an older Yarn-named Loom cache entry merely because it is still on disk.

If you need to search all callers of a descriptor, extract the whole JAR into
a temporary directory outside the repository. A shell `unzip` wildcard may
stop at a directory separator and silently omit subpackages. Search the
extracted classes for the exact descriptor, disassemble candidates, and remove
the extraction afterwards. Do not leave thousands of class files in the tree.

### Verifying A Mixin Injection

`Mixing X from ... into net.minecraft...` in `run/logs/debug.log` proves
registration, not an applied injection or an executed target. The
`:versions:1.21.1:fabric:runClient` task starts Fabric's Mojmap-named
development client from
`run/`.
Temporarily add `-Dmixin.debug.export=true` to
the client `vmArgs` in `versions/1.21.1/fabric/build.gradle`, launch
`:versions:1.21.1:fabric:runClient`, and
disassemble the transformed class under
`run/.mixin.out/class/<package path>/<Class>.class` with `javap -p -c`.
Classes are exported at load, so a later shutdown crash does not invalidate
the export.

An `@Inject` merges a `handler$<id>$rtx-remix-renderer$<handler name>` method
and a call at the intended offset: `invokespecial` for a private instance
handler, `invokestatic` for a static one. If the call is present but does not
fire, investigate vanilla's frustum, dimension, cloud-mode and weather gates.
Development exports and classes under the loader module's `build/classes/` use
Mojmap names. The final Fabric JAR is remapped to intermediary names; the final
Forge JarJar artifact remains Mojmap-named and is checked by
`verifyPackageJar`. Remove the diagnostic flag and export afterwards.

## Tests

```powershell
.\gradlew.bat test "-PmcVersion=1.21.1"
```

The root task aggregates every loader declared for the selected Minecraft
target, covering JVM-side behavior, data contracts, and shared integration
through each loader classpath. Use `-PmcVersion` and `-Ploader` to isolate one
target. Before launch, verify the declared distributable artifacts too:

```powershell
.\gradlew.bat package "-PmcVersion=1.21.1" -Parch=win64
```

The Forge package check inspects the final JarJar artifact: MixinExtras and its
metadata must be nested, processed mixin configs must use Mojmap selectors
without an SRG refmap, and representative shadow/accessor/injection selectors
must remain Mojmap-named. `ForgeMixinContractTest` resolves every required
shadow, accessor, invoker, injection method, and injection-point target against
the mapped, Forge-patched production game classes. These offline gates catch
mapping and packaging drift without launching Minecraft.

It does not cross the JNI boundary and it does not render, so it cannot tell
you that a change looks right. Declared loader test suites compile the shared code
without native staging. Each loader's `package` needs the bridge and runtime it
embeds, and each `runClient` task stages the shared runtime before launch. A
rendering change is not reviewed
until someone has looked at it in a running game: build and launch the selected
target with
`tools\rtx.bat launch --minecraft-version <version> --loader <loader-id>`, and
say in the pull request what you looked at and what you saw. Screenshots of the
before and after, taken from the same position, are the most useful thing you
can attach.

For wrapper changes, the same root Gradle workflow compiles the shim with its
mod callers and builds the bridge into `build/native/{win64|arm64}/`.
Visual Studio C++ tools and `JAVA_HOME` pointing to a 64-bit JDK 21 are
required. Gradle fetches the pinned runtime automatically when it is missing.
Use `.\tools\rtx.bat sdk local --path <runtime dir> --arch win64` for a local build,
as described in [Getting Started](docs/GETTING_STARTED.md#get-a-runtime).
Packman-managed runtimes in `remix-runtime/{win64|arm64}/` are junctions into
the shared cache. Never copy bridge outputs into them or commit SDKs or native
build outputs. Launch with `tools\rtx.bat launch` before requesting review on an
API change: Java compilation alone does not validate native loading.

The Python tooling has a separate check command:

```powershell
.\tools\rtx.bat check --tests
```

It uses the shared uv project and tracked `tools/uv.lock` to run Ruff format
checks and linting, ty type checks, and the pytest suite, including the
public-boundary gate. The bootstrap installs uv when needed and manages Python
>=3.15; uv >=0.13 is required. This check needs neither a GPU nor a staged
world, art pack, or runtime. See [Developer tooling](tools/README.md#configuration)
for configuration and assets.

Before publishing, include the commit-message boundary check:

```powershell
$env:PUBLIC_COMMIT_RANGE = "main..HEAD"
.\tools\rtx.bat check --tests
Remove-Item Env:PUBLIC_COMMIT_RANGE
```

Use the actual target branch instead of `main` if the change targets another
branch. Keep machine-local choices in ignored `tools/config.local.json`; the
shipped defaults pin the demo world and art pack and select no graphics preset.

To build an installable release, run
`.\gradlew.bat releaseArchive "-PmcVersion=1.21.1"`. It verifies
each declared loader component, stages it under
`build/release/components/<loader-id>/`, stages both runtime architectures once under
`build/release/runtime/`, and adds the RTX Remix Materials and RTX Remix
Showcase World zips, installer, documentation, and license notices. The
installer assembles the selected loader and host architecture into a
self-contained JAR. Standalone `package` artifacts remain self-contained and
use one JAR per loader and architecture.

The pack and world come from the `resourcePack` and `world` pins in
`tools/config.json` that development launches use, so moving a pin changes the
next release too.
`.\gradlew.bat stageReleaseAssets "-PmcVersion=1.21.1"` collects one JAR per
declared loader plus the Materials zip, Showcase World zip, and installer
bundle in `build/release-assets/`. Only these release tasks download the pack
and world; `build`, `test`, and `package` never do.

### Visual Comparisons

Capture both revisions from one dedicated, clean worktree so its
checkout-specific Prism instance keeps the save, pose, and `options.txt`
settings unchanged. Stop the client, check out the comparison revision detached, launch
it with `tools\rtx.bat launch` and capture it, then return to the feature
revision and repeat. The integrated Java facade and JNI sources switch with the
checkout. If its runtime manifest changed, restore that revision's pin with
`tools\rtx.bat sdk packman` before launching, or explicitly select the matching
local runtime. Keep the shipped `packaging/rtx.conf` matched to the runtime too.
`tools\rtx.bat launch` rebuilds and installs each revision, and refuses to start
while a client from the checkout is still running.

F1 hides the first-person hand as well as the HUD. Vanilla skips
`HeldItemRenderer.renderItem` when the HUD is hidden, and Remix captures from
that call. Do not use F1 for a hand or held-item comparison. To avoid chat text,
wait eleven seconds after the last command, beyond its ten-second fade.

[Remix debug views](docs/GETTING_STARTED.md#viewing-a-remix-debug-view) separate
geometry and material inputs from the final shaded image. Their indices belong
to the matching dxvk-remix source, not a stable mod enum. Read
[Rendering Diagnostics](docs/RENDERING_DIAGNOSTICS.md) before attributing a
clean geometry view with a final-image artifact to the capture path.

## Porting A Minecraft Version

Every supported target lives in the same checkout under
`versions/<minecraft-version>/`. The root `project-state.json` marks each
version `primary`, `maintenance`, or `archived` and declares exactly the
loaders CI must validate.

Keep a port low ceremony:

1. add the version to `project-state.json`;
2. add its `versions/<version>/minecraft/` integration;
3. add only the declared loader-provider hooks affected by API drift;
4. run target-specific build, package, and semantic fixtures; and
5. record live checks in the target-status report and pull request.

Use the same deterministic world, camera path, and shot set when comparing
loaders or versions. These fixtures test semantic parity, not byte-identical
sources. `tools\rtx.bat versions` reports the catalog in the checked-out
manifest; `tools\rtx.bat target-status` reports automated-contract, build,
artifact, and automated-live-run evidence and does not mutate or generate
source. A completed benchmark proves the declared fixture ran to completion;
visual or semantic parity remains an explicit reviewer attestation.

Do not introduce Stonecutter or source preprocessors merely to avoid a small
port. The canonical renderer and provider boundaries already share the stable
code. Gradle selects a version and loader at configuration time, so built JARs
contain no source-level version switches. Reconsider preprocessing only when
repeated ports demonstrate substantial duplication those boundaries cannot
absorb.

## Pull Requests

The GitHub repository is the source of truth. Fork it, make your change on a
branch, and open a pull request against `main`. That is where review and
merging happen, for NVIDIA developers as much as for anyone else. A maintainer
reviews on GitHub and, when a change warrants it, runs it on an RTX machine
before approving.

Keep a pull request to one logical change. Unrelated reformatting, renames, and
drive-by cleanups make review harder and are usually better as their own
request.

Write commit subjects in the imperative, describing what the commit changes
rather than the order it was written in: "Cap concurrent section builds", not
"fixed the thing from yesterday". Squash review fixups into the commits they
belong to before the final review pass, and make sure each commit builds on its
own. Commit messages and the pull request title and body are checked along
with the code, since the squashed commit is composed from them.

Every commit needs a `Signed-off-by` trailer. See
[Developer Certificate of Origin](#developer-certificate-of-origin) below.

Pull requests and pushes to `main` run the [build workflow](.github/workflows/build.yml)
on GitHub-hosted Windows runners. It validates `project-state.json` and runs
the build and tests for every declared Minecraft version and loader once.
The `build` and `check` status checks share those results.

For `build`, CI also packages and verifies each loader's universal
dual-architecture JAR. Each packaging job checks that the win64 and ARM64
bridge DLLs match their respective PDBs.

For `check`, the tooling job installs uv and runs `tools\rtx.bat check --tests`
for Ruff formatting and lint, ty, the Python tests, and the public-boundary
gate. On a pull request it also scans the added commit messages.

The workflow uses read-only repository permissions and no secrets, including
for fork pull requests. The builds fetch the pinned runtime from public
Packman, so they need no credentials. Never add private ones to it. The one
secret any workflow holds is the CurseForge token described under
[Releases](#releases).
Run `releaseArchive` locally when validating release packaging. A maintainer starts the separate
[`release`](.github/workflows/release.yml) workflow described under
[Releases](#releases).
Benchmarks are a developer tool, not a public pull request or post-merge gate:
measure a performance change locally and put the numbers, workload, and visual
checks in the description. Do not depend on access to additional CI services
or GPU runners to contribute.

A pull request needs the required maintainer approvals before it merges, and
any push to the branch, a rebase included, dismisses the approvals it has, so
push fixups before asking for review and rebase only to resolve a conflict. It
is merged as one squashed commit, so write the pull request description as the
commit message you want to end up with.

## Releases

A maintainer releases by raising the authoritative version in
`project-state.json`, merging that, and running the
[`release`](.github/workflows/release.yml) workflow from the Actions tab. It
builds the selected Minecraft target's manifest-derived release assets with
`stageReleaseAssets` on a GitHub-hosted runner. The same job verifies and
uploads its win64 and ARM64 `remixbridge.dll` and `remixbridge.pdb` pairs as
the `minecraft-bridge-release` Actions artifact. The default target uses
`v<mod-version>`; another target uses
`mc/<minecraft-version>/v<mod-version>` so versions can ship independently.
Tags are immutable, and existing published tag names are never rewritten.

A draft has no tag yet. A person writes the release notes from the squashed
commits since the last release tag and pastes them into the draft, installs
the draft's bundle on an RTX machine to smoke-test it, then publishes it;
GitHub creates the tag at that moment. The release page is the changelog.

Publishing starts the [`curseforge`](.github/workflows/curseforge.yml)
workflow, which uploads each loader's JAR to the mod's CurseForge project as
two files. A release JAR holds the runtime for both architectures and is
larger than CurseForge takes, so the workflow makes one copy per architecture
without the other's runtime, as the installer does for one machine. The x64
copy is the main file, which CurseForge's app installs, and the ARM64 copy is
an additional file under it, for a person to download. CurseForge also refuses
a file that contains a program, so the copies lack the runtime's
`crashpad_handler.exe` and `usdg-converter.exe`. Every other entry is as the
release JAR has it; the run's summary records each copy's size and SHA-256.

Both copies are checked before either is uploaded. Any other program in a
JAR stops that loader's upload, and so does a copy over `CURSEFORGE_MAX_BYTES`
in the workflow. CurseForge does not publish its limit, so that value is a
little over the largest file it is known to have taken, and CurseForge can
still refuse a copy that passes; raise the value once a larger file has gone
through. A Minecraft version, loader, or other game version that CurseForge
does not list exactly once also stops the upload, so a file is never uploaded
with a tag missing. The installer bundle, the Materials pack, and the world
are not uploaded. A pre-release uploads as beta files.

The CurseForge changelog is the release notes from their first `## ` heading
on. Keep what only fits the GitHub release above that heading: download links,
which CurseForge forbids, the installer steps, and the table of files. A
changelog that would still hold a GitHub download link stops the upload.

The token is the repository's only secret, `CURSEFORGE_API_TOKEN`, and the
upload job alone reads it. The organization has no deployment environments to
scope it to, so any workflow on a branch pushed to this repository could read
it; keep work branches on forks. The job that plans and the job that uploads
can only read the repository.

A release event runs the workflow file of the tagged commit, so a release
drafted from a commit without the workflow does not start it. Upload that
release from the Actions tab with the release's tag. To repeat a failed
upload, re-run the failed jobs of its run, which repeats only those loaders. A
re-run uploads both of a loader's files, so if its main file had already gone
up, remove that file from CurseForge first; the run's summary records its id.
A new run from the Actions tab uploads every loader again, so after a fix to
the workflow, remove from CurseForge any file the failed run already uploaded.
The hold option leaves the files unreleased on CurseForge until a person
releases them there.

To rehearse an upload before publishing, run the workflow from the Actions tab
with the draft's tag and hold ticked. A draft is refused without hold, so its
files never show on CurseForge before the release is public. Publishing the
release uploads again, so remove the rehearsal's files on CurseForge first.
GitHub shows a draft to nothing below write access, so a run with hold starts
one more job, the only one with `contents: write`. It holds no secret, runs no
checkout, and writes nothing to the repository: it reads the draft and passes
its JARs to the upload job as a one-day artifact of the run.

## Developer Certificate of Origin

This project uses the Developer Certificate of Origin (DCO). There is no
Contributor License Agreement to sign. Every commit must carry a
`Signed-off-by` trailer certifying that you have the right to submit the work
under this project's license.

Git adds the trailer for you with `-s`:

```bash
git commit -s -m "Short description of the change"
```

Git uses your configured committer name and email for the trailer. Check your
identity before committing:

```bash
git config user.name
git config user.email
```

Three rules apply:

1. Use your real name. Anonymous contributions and pseudonyms cannot be
   accepted.
2. The sign-off address must match the commit author address.
3. Every commit in the pull request needs the trailer, not only the last one.

To add the trailer to the most recent commit:

```bash
git commit --amend -s --no-edit
```

To add it to every commit on a branch cut from `main`:

```bash
git rebase --signoff main
```

Both commands rewrite history, so force-push the branch afterwards.

### Developer Certificate of Origin 1.1

The full text of the certificate you agree to by signing off is reproduced
below and is also available at <https://developercertificate.org/>.

```
Developer Certificate of Origin
Version 1.1

Copyright (C) 2004, 2006 The Linux Foundation and its contributors.

Everyone is permitted to copy and distribute verbatim copies of this
license document, but changing it is not allowed.


Developer's Certificate of Origin 1.1

By making a contribution to this project, I certify that:

(a) The contribution was created in whole or in part by me and I
    have the right to submit it under the open source license
    indicated in the file; or

(b) The contribution is based upon previous work that, to the best
    of my knowledge, is covered under an appropriate open source
    license and I have the right under that license to submit that
    work with modifications, whether created in whole or in part
    by me, under the same open source license (unless I am
    permitted to submit under a different license), as indicated
    in the file; or

(c) The contribution was provided directly to me by some other
    person who certified (a), (b) or (c) and I have not modified
    it.

(d) I understand and agree that this project and the contribution
    are public and that a record of the contribution (including all
    personal information I submit with it, including my sign-off) is
    maintained indefinitely and may be redistributed consistent with
    this project or the open source license(s) involved.
```

## Reporting Bugs

A bug report is not a contribution you have to build: open an issue on the
project's [issue tracker](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/issues),
and include everything listed in
[Reporting a Bug](docs/PLAYING.md#reporting-a-bug).
For wrapper failures, include the JDK version and failing Java stack trace or
native crash log as well.
Include the player's F3 coordinates. Held-item precision artifacts can appear
only thousands of blocks from the world origin.

[Reporting a Bug](docs/PLAYING.md#reporting-a-bug) also says which problems
belong to the runtime and go to the
[RTX Remix tracker](https://github.com/NVIDIAGameWorks/rtx-remix/issues)
instead; dxvk-remix itself takes no issues.

## Licensing Of Contributions

Contributions are accepted under the Apache License, Version 2.0, the same
license that covers this repository. See [LICENSE](LICENSE) for the full text,
[NOTICE](NOTICE) for attribution, and
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for components carrying other
licenses. If your change vendors third-party code, add it to
`THIRD_PARTY_NOTICES.md` in the same pull request. Vendored code must have a
license compatible with this project's Apache-2.0 distribution. Do not copy,
translate, or lightly rewrite GPL-, LGPL-, or AGPL-licensed rendering-mod code
into this tree. A reference can inform an approach, but the submitted
implementation must be independently written against the Remix API and
Minecraft's interfaces, with rights you can certify through the DCO sign-off.
