# RTX Remix for Minecraft

Play Minecraft Java Edition 1.21.1 with real-time path tracing on a GeForce RTX
GPU, powered by NVIDIA RTX Remix.

## What To Expect

This is a beta. It was built as a technology showcase, but we love Minecraft
and want it to succeed as a rendering mod. We tuned it against one showcase
world, built for this project by [BlockWorks](https://www.blockworks.uk/) (see
[Showcase World And Materials Pack](#showcase-world-and-materials-pack)), and the places
that world visits are where it looks and runs best. We have worked hard to fix
as many issues as we could, but it ships with
[known issues](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/issues),
and there are certainly bugs yet to be discovered.

Three areas have had less attention than the rest:

- **Other mods.** It has had limited testing alongside other mods, and a
  renderer that takes over the scene the way this one does is likely to
  conflict with anything that changes rendering or the chunk pipeline.
- **A full playthrough.** Blocks, mobs, dimensions, and situations the showcase
  never reaches have had less care, and some will look wrong or run slowly.
- **Other versions.** The complete renderer targets Minecraft 1.21.1, chosen
  because that is where the modding community is today. The repository keeps
  each Minecraft target under `versions/<version>/`; 1.21.1 currently declares
  Fabric, Forge, and NeoForge without copying the canonical renderer.

We hope the community helps fill it out. If something breaks,
[report it](docs/PLAYING.md#reporting-a-bug); if you can fix it, see
[Contributing](#contributing).

## Download

Download the installer bundle,
`rtx-remix-renderer-mc<minecraft-version>-<mod-version>-installer.zip`,
from the
[Releases page](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/releases/latest).
It holds one thin component for each loader declared by the release
(currently Fabric, Forge, and NeoForge), both supported native runtimes, the
[RTX Remix Materials pack and the RTX Remix Showcase World](#showcase-world-and-materials-pack),
and the installer that sets them up. The installer asks which loader to use;
it combines that component with the host architecture's runtime and installs
the resulting self-contained JAR. For manual installation, download the
matching loader's universal JAR published separately with the release; it
contains both supported native architectures.

## Install in four steps

1. Extract the installer bundle.
2. Double-click `install.bat` and follow the menu. Pick a launcher, keep
   RTX Remix Renderer, RTX Remix Materials, and RTX Remix Showcase World
   ticked, choose a loader offered by the release, and press Enter on Continue.
3. Sign in, and launch the **NVIDIA RTX Remix for Minecraft** profile from
   your launcher.
4. Open Singleplayer and choose **NVIDIA RTX Demo**.

The step-by-step version, with launcher advice and troubleshooting, is in
[Playing](docs/PLAYING.md).

## Requirements

- Windows 10 or 11, x64 or ARM64.
- Minecraft Java Edition 1.21.1, on a Microsoft account that owns the game.
- A GeForce RTX 30-series or newer GPU with NVIDIA driver 616.92 or newer.
- About 5 GB of free disk space while installing; about 3 GB stays in use.
- An internet connection while the installer runs.
- 16 GB of system memory is recommended.

Java 21, the selected mod loader, and the RTX Remix runtime are installed for
you by the release installer. Fabric API is installed only when you choose
Fabric; Forge and NeoForge do not use it.

Building and running from source has its own
[prerequisites](docs/GETTING_STARTED.md#prerequisites), including Prism
Launcher, signed in to a Microsoft account that owns Minecraft: Java Edition.

## Crash Reports And Privacy

The mod collects no data of its own. The RTX Remix runtime it carries can send
basic session information and crash reports to NVIDIA. Its First Use Guide asks
about both, with both on by default, and the Permissions tab of the RTX Remix
Graphics Settings menu changes them at any time.
[Crash Reports And Privacy](docs/PLAYING.md#crash-reports-and-privacy) lists
what is sent.

## What it does

**Every block, mob, and item is lit by a path tracer.** Light bounces off walls,
through glass, and out of torches the way it does in a film renderer, so shadows,
reflections, and the colour a nearby block casts on its neighbours are all
computed rather than painted in.

**The look follows the game.** Time of day, weather, and being underwater each
bring their own lighting, and a map author can attach a look to a place in the
world. Nothing needs switching on.

**A new block.** The Copper Beacon is a directional lamp you can place or
carry, and its beam is a real light that picks out walls, rain, and anything
standing in it.

**Camera flythroughs.** Record a path by walking it, then replay it, for a video
or for an exact before-and-after comparison.

**A settings screen in the game.** Distances, framerate, sky, lighting,
exposure, and materials, all in Options, with no config files to edit, and a
button into Remix's own Graphics Settings for the quality tier.

## Showcase World And Materials Pack

Two extras go with the mod. Each release carries both, inside the installer
bundle and as files of their own, and the installer puts them in place. The
developer launcher in [`tools/`](tools/README.md) downloads both the first
time it runs and launches into the world with the pack on.

- **RTX Remix Materials**, a texture resource pack created by an art team at
  NVIDIA, is the look the renderer was made for, and the recommended way to
  play. The installer turns it on above the textures built into the mod and
  below your own packs. Without it, the mod's built-in baseline textures give
  vanilla's textures simpler materials. Its normal and specular maps follow the
  [LabPBR standard](https://shaderlabs.org/wiki/LabPBR_Material_Standard), so
  other renderers and shader packs that read LabPBR may be able to use it too,
  but it has only been tested with this mod. Its `_sss` subsurface maps are
  this mod's own addition, described in
  [Resource Packs](docs/RESOURCE_PACKS.md).
- **RTX Remix Showcase World**, the map the renderer was tuned against, was
  built for this project by BlockWorks: [website](https://www.blockworks.uk/),
  [YouTube](https://www.youtube.com/@BlockWorksYT),
  [X](https://x.com/BlockWorksYT), and
  [Instagram](https://www.instagram.com/blockworks/). The installer unpacks it
  as **NVIDIA RTX Demo** under Singleplayer, and never overwrites a copy you
  already have.

To add either by hand, take `RTX-Remix-Materials-<version>.zip` or
`RTX-Remix-Showcase-World-<version>.zip` from the release and follow
[Installing Without The Installer](docs/PLAYING.md#installing-without-the-installer).

## Start Here

| You want to | Read |
|---|---|
| Play with path tracing | [Playing](docs/PLAYING.md) |
| Check the known issues | [Issue tracker](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/issues) |
| Play on a server | [Multiplayer](docs/PLAYING.md#multiplayer) |
| Configure the renderer | [Settings](docs/SETTINGS.md) |
| Look up a command, a key, or a mod-added block | [In-Game Guide](docs/IN_GAME_GUIDE.md) |
| Give your own map its own lighting | [Gameplay-driven profiles](packaging/rtx-remix/mods/minecraft-logic/README.md) |
| Make a texture pack this renderer understands | [Resource Packs](docs/RESOURCE_PACKS.md) |
| Record a camera flythrough | [Camera Paths](docs/CAMERA_PATHS.md) |
| Install, repair, or uninstall in detail | [packaging/INSTALL.md](packaging/INSTALL.md) |
| Build and run from source | [Getting Started](docs/GETTING_STARTED.md) |
| Understand loader and version ownership | [Multi-Loader Architecture](docs/MULTI_LOADER_ARCHITECTURE.md) |
| Tune the developer knobs behind the renderer | [Tuning](docs/TUNING.md) |
| Diagnose a rendering or native integration problem | [Rendering Diagnostics](docs/RENDERING_DIAGNOSTICS.md) |
| Contribute a change | [CONTRIBUTING.md](CONTRIBUTING.md) |
| Report a bug | [Reporting a Bug](docs/PLAYING.md#reporting-a-bug) |
| Report a security vulnerability | [SECURITY.md](SECURITY.md) |
| See what changed | [Releases](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/releases) |

## Source And Tooling Layout

| Path | Purpose |
|---|---|
| `renderer-core/` | Loader-neutral renderer behavior, resources, frame ordering, and core tests |
| `versions/<version>/minecraft/` | Capture, game integration, UI, and tests shared by that Minecraft target |
| `versions/<version>/<loader>/` | Thin declared loader adapter for that Minecraft target |
| `rtxremix-java/` | Minecraft-agnostic Java facade and JNI bridge over the RTX Remix C API |
| `tools/` | Developer launcher, benchmarks, profiling, SDK staging, and development installation |
| `packman/` | Packman bootstrap and runtime package pins |
| `packaging/` | Multi-loader release installer, runtime defaults, and distribution payload |
| `docs/` | Player, authoring, and source-build guides |

NVIDIA maintains some release and CI tooling outside this repository. It is
not required by the public Gradle build, the developer tools, or the installed
mod.

## Contributing

External contributions are welcome, and the gaps above are where help matters
most: compatibility with other mods, coverage of the blocks, mobs, and places a
real playthrough reaches, and performance on hardware we do not have. Fork this
repository, create a development branch, and submit a pull request. Sign off
each commit with `git commit -s` to certify it under the
[Developer Certificate of Origin](https://developercertificate.org/); there is
no Contributor License Agreement to sign. See [CONTRIBUTING.md](CONTRIBUTING.md)
for the full guidelines.

Renderer behavior lives in `renderer-core/`, and version-specific Minecraft
integration lives under `versions/<version>/minecraft/`. Loader modules
declared by `project-state.json` only register events, translate signatures,
and provide genuine loader differences. The neutral root enumerates that
catalog for build, test, package, and release tasks; Minecraft 1.21.1 currently
declares Fabric, Forge, and NeoForge. See
[Multi-Loader Architecture](docs/MULTI_LOADER_ARCHITECTURE.md) for the
approachable overview and [AGENTS.md](AGENTS.md) for detailed invariants and
validation rules.

## License

This project is licensed under the Apache License, Version 2.0 (`Apache-2.0`).
See the [LICENSE](LICENSE) file. Attribution notices are in [NOTICE](NOTICE),
and third-party software distributed with this project is documented in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). The mod JAR and the
installer bundle on the Releases page also carry the RTX Remix runtime, whose
NVIDIA components are covered by their own license terms;
THIRD_PARTY_NOTICES.md lists them.

NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR
MICROSOFT. Minecraft is a trademark of Mojang Synergies AB.

NVIDIA, GeForce, and RTX are trademarks and/or registered trademarks of NVIDIA
Corporation in the U.S. and other countries.
