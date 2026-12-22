# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""Catalog-driven loader behavior owned by packaging/installer.ps1."""

import json
import os
import shutil
import subprocess
import zipfile
from copy import deepcopy
from pathlib import Path

import pytest
from conftest import write_default_version_release_state

from rtx_tools import loader_registry
from rtx_tools.benchmark import util

pytestmark = pytest.mark.skipif(os.name != "nt", reason="Windows PowerShell runs the installer")

INSTALLER = util.PROJECT_DIR / "packaging" / "installer.ps1"
PROJECT_STATE = loader_registry.load_registry()
MC_VERSION = PROJECT_STATE.minecraft_version
FABRIC_VERSION = PROJECT_STATE.get("fabric").version
FORGE_VERSION = PROJECT_STATE.get("forge").version
NEOFORGE_VERSION = PROJECT_STATE.get("neoforge").version
FABRIC_PROFILE = f"fabric-loader-{FABRIC_VERSION}-{MC_VERSION}"
FORGE_PROFILE = f"{MC_VERSION}-forge-{FORGE_VERSION}"
NEOFORGE_PROFILE = f"neoforge-{NEOFORGE_VERSION}"

HARNESS = r"""
param([string]$Installer, [string]$Loaded, [string]$Action, [string]$Root, [string]$Path,
      [string]$Loader, [string]$Launcher, [string]$JavaExe)
$ast = [System.Management.Automation.Language.Parser]::ParseFile($Installer, [ref]$null, [ref]$null)
$entryPoint = $ast.EndBlock.Statements[-1]
$start = $ast.ParamBlock.Extent.EndOffset
$body = $ast.Extent.Text.Substring($start, $entryPoint.Extent.StartOffset - $start)
[IO.File]::WriteAllText($Loaded, $body, [Text.UTF8Encoding]::new($true))
. $Loaded
switch ($Action) {
    'Dist' {
        $script:SCRIPT_DIR = $Root
        $env:RTXREMIX_PROJECT_STATE = Join-Path $Root 'project-state.json'
        Initialize-LoaderCatalog
        Split-Path -Leaf (Get-DistModJar -ModLoader $Loader)
    }
    'Preflight' {
        $script:SCRIPT_DIR = $Root
        $env:RTXREMIX_PROJECT_STATE = Join-Path $Root 'project-state.json'
        Initialize-LoaderCatalog
        Test-ModInstallPayload -ModLoader $Loader
        Write-Host 'Ready'
    }
    'PrismSwitch' {
        Initialize-PrismInstance -InstanceDir $Path -ModLoader $Loader
    }
    'PreserveLoader' {
        $detected = [pscustomobject]@{ ModLoaders = @{ $Launcher = $Loader } }
        Select-ModLoader -Mode Upgrade -Launcher $Launcher -DetectedState $detected
    }
    'RemoveApi' {
        Remove-FabricApiForNonFabric -McDir $Path -Launcher $Launcher -ModLoader $Loader
    }
    'RemoveArtifacts' {
        Initialize-LoaderCatalog
        Remove-ModArtifacts -McDir $Path -Launcher $Launcher -ModLoader $Loader
    }
    'LoaderProfile' {
        Ensure-MsLoaderProfile -ModLoader $Loader
    }
    'InstallLoader' {
        function Invoke-VerifiedDownload {
            param([string]$Url, [string]$Destination, [string]$ExpectedSha256, [string]$ChecksumUrl)
            [IO.File]::WriteAllText($Destination, 'installer')
            Write-Host "Download: $Url"
            Write-Host "Checksum: $ChecksumUrl"
        }
        Initialize-Session
        Initialize-MicrosoftLoaderInstaller -JavaExe $JavaExe -ModLoader $Loader
    }
    'ResolveJava' {
        $script:MANAGED_JDK_DIR = $Root
        function Get-Command { [pscustomobject]@{ Source = $JavaExe } }
        function Get-JavaMajor { param([string]$Candidate) if ($Candidate -eq $JavaExe) { 17 } else { 21 } }
        Resolve-JavaForLoaderInstaller -ModLoader $Loader
    }
    'ProfileDir' {
        Get-MsProfileGameDir -ModLoader $Loader
    }
    'PrismInstanceDir' {
        Get-PrismInstanceDir -DataDir $Root
    }
    'UninstallBoth' {
        function Get-DetectedState {
            [pscustomobject]@{
                ModInstalled = @{ Prism = 'fabric.jar'; Microsoft = 'forge.jar' }
                ModLoaders = @{ Prism = 'Fabric'; Microsoft = 'Forge' }
                PrismDataDir = $Root
            }
        }
        function Select-LauncherForUninstall { 'Both' }
        function Get-InstalledModVersion {
            param([string]$McDir, [string]$ModLoader)
            "rtx-remix-renderer-$($ModLoader.ToLowerInvariant()).jar"
        }
        function Remove-ModArtifacts {
            param([string]$McDir, [string]$Launcher, [string]$ModLoader)
            Write-Host "Removed: $Launcher/$ModLoader"
        }
        Invoke-Uninstall -Unattended -AcknowledgeDataLoss
    }
    'RemoveOppositeProfile' {
        Remove-OtherManagedMsProfiles -SelectedModLoader $Loader
    }
    'ArtifactLoader' {
        Get-ModArtifactLoader -FileName $Path
    }
    'InstallMod' {
        $script:SCRIPT_DIR = $Root
        $env:RTXREMIX_PROJECT_STATE = Join-Path $Root 'project-state.json'
        Initialize-LoaderCatalog
        Initialize-Session
        Install-ModFiles -McDir $Path -ModLoader $Loader
    }
    'Version' {
        function Invoke-Menu {
            param([string]$Title, [array]$Items, [string]$Selected)
            Write-Host "Asked: $Title"
            return $Items[0].Value
        }
        $null = Select-MinecraftVersion
        Write-Host "Selected: $script:MC_VERSION"
        Write-Host "Available: $($script:AVAILABLE_MINECRAFT_VERSIONS -join ',')"
    }
    default { throw "Unknown action: $Action" }
}
"""


def run_harness(tmp_path: Path, *arguments: str, env: dict[str, str] | None = None) -> subprocess.CompletedProcess[str]:
    harness = tmp_path / "harness.ps1"
    harness.write_text(HARNESS, encoding="ascii")
    return subprocess.run(
        [
            "powershell",
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy",
            "Bypass",
            "-File",
            str(harness),
            "-Installer",
            str(INSTALLER),
            "-Loaded",
            str(tmp_path / "installer-functions.ps1"),
            *arguments,
        ],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
        env=env,
    )


def write_preflight_release(root: Path, *, texture_name: str = "runtime-texture.dds") -> tuple[str, Path]:
    write_default_version_release_state(root / "project-state.json")
    component = root / "components" / "fabric" / "rtx-remix-renderer-fabric-thin.jar"
    component.parent.mkdir(parents=True)
    with zipfile.ZipFile(component, "w") as archive:
        archive.writestr("fabric.mod.json", "{}")
    windows_arch = os.environ.get("PROCESSOR_ARCHITEW6432") or os.environ.get("PROCESSOR_ARCHITECTURE", "")
    host_arch = "arm64" if windows_arch.lower() == "arm64" else "win64"
    sdk = root / "runtime" / "native" / f"remix-sdk-{host_arch}"
    sdk.mkdir(parents=True)
    (sdk / "d3d9.dll").write_bytes(b"runtime")
    bridge = sdk / "remixbridge.dll"
    bridge.write_bytes(b"bridge")
    (root / "runtime" / "native" / "rtx.conf").write_text("rtx.showUI = False\n", encoding="utf-8")
    texture = root / "runtime" / "native" / "textures" / texture_name
    texture.parent.mkdir(parents=True)
    texture.write_bytes(b"texture")
    license_file = root / "runtime" / "packaging" / "licenses" / "runtime.txt"
    license_file.parent.mkdir(parents=True)
    license_file.write_text("license", encoding="utf-8")
    return host_arch, bridge


def multi_version_release(tmp_path: Path, *packaged_versions: str) -> tuple[Path, dict[str, str]]:
    state = json.loads((util.PROJECT_DIR / "project-state.json").read_text(encoding="utf-8"))
    second = deepcopy(state["versions"]["1.21.1"])
    second["minecraft"]["version"] = "1.20.1"
    second["minecraft"]["module"] = "versions/1.20.1/minecraft"
    for loader_id, loader in second["loaders"].items():
        loader["module"] = f"versions/1.20.1/{loader_id}"
    state["versions"]["1.20.1"] = second
    manifest = tmp_path / "project-state.json"
    manifest.write_text(json.dumps(state), encoding="utf-8")
    for version in packaged_versions:
        for loader_id in state["versions"][version]["loaders"]:
            (tmp_path / "components" / version / loader_id).mkdir(parents=True, exist_ok=True)
    return manifest, {**os.environ, "RTXREMIX_PROJECT_STATE": str(manifest)}


def test_unattended_uninstall_accepts_both_launchers_without_one_loader():
    text = INSTALLER.read_text(encoding="utf-8-sig")
    assert "[ValidateSet('Prism', 'Microsoft', 'Both')]" in text
    assert "-not ($Mode -eq 'Uninstall' -and $Launcher -eq 'Both')" in text
    assert "$Launcher -eq 'Both' -and $Mode -ne 'Uninstall'" in text


def test_uninstall_removes_legacy_water_normals_but_preserves_other_textures(tmp_path: Path):
    game = tmp_path / "game"
    write_paths = {
        "mods/rtx-remix-renderer-fabric.jar",
        "textures/water_normals_flipbook.dds",
        "textures/overcast_thunderstorm_bc6u.dds",
        "textures/custom.dds",
    }
    for relative in write_paths:
        path = game / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(b"fixture")

    result = run_harness(
        tmp_path,
        "-Action",
        "RemoveArtifacts",
        "-Path",
        str(game),
        "-Loader",
        "Fabric",
        "-Launcher",
        "Prism",
    )

    assert result.returncode == 0, result.stdout + result.stderr
    assert not (game / "textures/water_normals_flipbook.dds").exists()
    assert not (game / "textures/overcast_thunderstorm_bc6u.dds").exists()
    assert (game / "textures/custom.dds").read_bytes() == b"fixture"


def test_release_jar_is_selected_from_the_requested_loader_directory(tmp_path: Path):
    root = tmp_path / "release"
    root.mkdir()
    write_default_version_release_state(root / "project-state.json")
    for loader, name in (
        ("fabric", "rtx-remix-renderer-fabric.jar"),
        ("forge", "rtx-remix-renderer-forge-all.jar"),
        ("neoforge", "rtx-remix-renderer-neoforge.jar"),
    ):
        directory = root / "components" / loader
        directory.mkdir(parents=True)
        (directory / name).touch()

    for loader, expected in (
        ("Fabric", "rtx-remix-renderer-fabric.jar"),
        ("Forge", "rtx-remix-renderer-forge-all.jar"),
        ("NeoForge", "rtx-remix-renderer-neoforge.jar"),
    ):
        result = run_harness(tmp_path, "-Action", "Dist", "-Root", str(root), "-Loader", loader)
        assert result.returncode == 0, result.stdout + result.stderr
        assert result.stdout.strip() == expected


def test_mod_install_preflight_accepts_the_staged_texture_inventory_without_naming_a_texture(tmp_path: Path):
    root = tmp_path / "release"
    root.mkdir()
    write_preflight_release(root, texture_name="future-runtime-texture.dds")

    result = run_harness(tmp_path, "-Action", "Preflight", "-Root", str(root), "-Loader", "Fabric")

    assert result.returncode == 0, result.stdout + result.stderr
    assert result.stdout.strip() == "Ready"


def test_mod_install_preflight_reports_a_missing_host_runtime_file(tmp_path: Path):
    root = tmp_path / "release"
    root.mkdir()
    host_arch, bridge = write_preflight_release(root)
    bridge.unlink()

    result = run_harness(tmp_path, "-Action", "Preflight", "-Root", str(root), "-Loader", "Fabric")

    assert result.returncode != 0
    assert f"missing native/remix-sdk-{host_arch}/remixbridge.dll" in result.stdout + result.stderr


def test_installer_assembles_one_host_runtime_into_the_selected_loader_jar(tmp_path: Path):
    root = tmp_path / "release"
    root.mkdir()
    write_default_version_release_state(root / "project-state.json")
    shutil.copy2(util.PROJECT_DIR / "packaging" / "migrate_resource_packs.ps1", root)
    component = root / "components" / "fabric" / "rtx-remix-renderer-0.1.1-mc1.21.1-fabric-thin.jar"
    component.parent.mkdir(parents=True)
    with zipfile.ZipFile(component, "w") as archive:
        archive.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n")
        archive.writestr("fabric.mod.json", "{}")
        archive.writestr("rtx-remix-shipped-payload.sha256", "")
        archive.writestr("example/Mod.class", b"class")
    for arch in PROJECT_STATE.architectures:
        sdk = root / "runtime" / "native" / f"remix-sdk-{arch}"
        sdk.mkdir(parents=True)
        (sdk / "d3d9.dll").write_bytes(arch.encode())
        (sdk / "remixbridge.dll").write_bytes(b"bridge")
    (root / "runtime" / "native" / "rtx.conf").write_text("rtx.showUI = False\n", encoding="utf-8")
    texture = root / "runtime" / "native" / "textures" / "overcast_thunderstorm_bc6u.dds"
    texture.parent.mkdir(parents=True)
    texture.write_bytes(b"texture")
    license_file = root / "runtime" / "packaging" / "licenses" / "runtime.txt"
    license_file.parent.mkdir(parents=True)
    license_file.write_text("license", encoding="utf-8")
    game = tmp_path / "game"

    result = run_harness(
        tmp_path,
        "-Action",
        "InstallMod",
        "-Root",
        str(root),
        "-Path",
        str(game),
        "-Loader",
        "Fabric",
    )

    assert result.returncode == 0, result.stdout + result.stderr
    installed = game / "mods" / PROJECT_STATE.get("fabric").installed_jar
    with zipfile.ZipFile(installed) as archive:
        names = set(archive.namelist())
    windows_arch = os.environ.get("PROCESSOR_ARCHITEW6432") or os.environ.get("PROCESSOR_ARCHITECTURE", "")
    host_arch = "arm64" if windows_arch.lower() == "arm64" else "win64"
    other_arch = "win64" if host_arch == "arm64" else "arm64"
    assert f"native/remix-sdk-{host_arch}/d3d9.dll" in names
    assert f"native/remix-sdk-{other_arch}/d3d9.dll" not in names
    assert "native/rtx.conf" in names
    assert "native/textures/overcast_thunderstorm_bc6u.dds" in names
    assert "packaging/licenses/runtime.txt" in names


def test_installer_reports_a_self_contained_jar_for_the_wrong_architecture(tmp_path: Path):
    root = tmp_path / "release"
    root.mkdir()
    write_default_version_release_state(root / "project-state.json")
    shutil.copy2(util.PROJECT_DIR / "packaging" / "migrate_resource_packs.ps1", root)
    windows_arch = os.environ.get("PROCESSOR_ARCHITEW6432") or os.environ.get("PROCESSOR_ARCHITECTURE", "")
    host_arch = "arm64" if windows_arch.lower() == "arm64" else "win64"
    other_arch = "win64" if host_arch == "arm64" else "arm64"
    packaged = root / "components" / "fabric" / f"rtx-remix-renderer-0.1.1-mc1.21.1-fabric-{other_arch}.jar"
    packaged.parent.mkdir(parents=True)
    with zipfile.ZipFile(packaged, "w") as archive:
        archive.writestr(f"native/remix-sdk-{other_arch}/d3d9.dll", b"runtime")
        archive.writestr("native/rtx.conf", b"config")

    result = run_harness(
        tmp_path,
        "-Action",
        "InstallMod",
        "-Root",
        str(root),
        "-Path",
        str(tmp_path / "game"),
        "-Loader",
        "Fabric",
    )

    assert result.returncode != 0
    assert f"contains a runtime for {other_arch}, but this host requires {host_arch}" in result.stdout + result.stderr
    assert "component collision" not in (result.stdout + result.stderr).lower()


def test_prism_instance_directory_follows_launcher_configuration(tmp_path: Path):
    data_dir = tmp_path / "prism"
    data_dir.mkdir()
    custom = tmp_path / "custom-instances"
    (data_dir / "prismlauncher.cfg").write_text(
        f'InstanceDir="{custom}"\n',
        encoding="utf-8",
    )

    result = run_harness(
        tmp_path,
        "-Action",
        "PrismInstanceDir",
        "-Root",
        str(data_dir),
    )

    assert result.returncode == 0, result.stdout + result.stderr
    assert Path(result.stdout.strip()) == custom / "NVIDIA RTX Remix for Minecraft"


@pytest.mark.parametrize(
    ("loader", "uid", "version"),
    [
        ("Forge", "net.minecraftforge", FORGE_VERSION),
        ("NeoForge", "net.neoforged", NEOFORGE_VERSION),
    ],
)
def test_prism_switch_replaces_only_the_loader_component(tmp_path: Path, loader: str, uid: str, version: str):
    instance = tmp_path / "instance"
    instance.mkdir()
    (instance / "instance.cfg").write_text("InstanceType=OneSix\r\n", encoding="utf-8")
    pack = {
        "components": [
            {"uid": "net.minecraft", "version": MC_VERSION, "important": True},
            {"uid": "net.fabricmc.fabric-loader", "version": "old"},
            {"uid": "net.minecraftforge", "version": "old"},
            {"uid": "net.neoforged", "version": "old"},
            {"uid": "example.unrelated", "version": "keep"},
        ],
        "formatVersion": 1,
    }
    (instance / "mmc-pack.json").write_text(json.dumps(pack), encoding="utf-8")

    result = run_harness(tmp_path, "-Action", "PrismSwitch", "-Path", str(instance), "-Loader", loader)

    assert result.returncode == 0, result.stdout + result.stderr
    written = json.loads((instance / "mmc-pack.json").read_text(encoding="utf-8-sig"))
    components = {component["uid"]: component for component in written["components"]}
    assert "net.fabricmc.fabric-loader" not in components
    assert set(components).isdisjoint({"net.minecraftforge", "net.neoforged"} - {uid})
    assert components[uid]["version"] == version
    assert components["example.unrelated"]["version"] == "keep"
    assert (instance / "mmc-pack.json.bak").exists()


@pytest.mark.parametrize("loader", [loader.display_name for loader in PROJECT_STATE.loaders])
def test_upgrade_preserves_the_installed_loader(tmp_path: Path, loader: str):
    result = run_harness(
        tmp_path,
        "-Action",
        "PreserveLoader",
        "-Launcher",
        "Prism",
        "-Loader",
        loader,
    )
    assert result.returncode == 0, result.stdout + result.stderr
    assert result.stdout.splitlines()[-1] == loader


@pytest.mark.parametrize("loader", ["Forge", "NeoForge"])
def test_switching_prism_to_non_fabric_removes_fabric_api(tmp_path: Path, loader: str):
    mods = tmp_path / "game" / "mods"
    mods.mkdir(parents=True)
    (mods / "fabric-api-old.jar").touch()
    (mods / "unrelated.jar").touch()

    result = run_harness(
        tmp_path,
        "-Action",
        "RemoveApi",
        "-Path",
        str(tmp_path / "game"),
        "-Launcher",
        "Prism",
        "-Loader",
        loader,
    )

    assert result.returncode == 0, result.stdout + result.stderr
    assert not (mods / "fabric-api-old.jar").exists()
    assert (mods / "unrelated.jar").exists()


@pytest.mark.parametrize("loader", ["Forge", "NeoForge"])
def test_non_fabric_in_shared_microsoft_mods_does_not_remove_fabric_api(tmp_path: Path, loader: str):
    mods = tmp_path / "game" / "mods"
    mods.mkdir(parents=True)
    (mods / "fabric-api-old.jar").touch()

    result = run_harness(
        tmp_path,
        "-Action",
        "RemoveApi",
        "-Path",
        str(tmp_path / "game"),
        "-Launcher",
        "Microsoft",
        "-Loader",
        loader,
    )

    assert result.returncode == 0, result.stdout + result.stderr
    assert (mods / "fabric-api-old.jar").exists()


@pytest.mark.parametrize("filename", ["launcher_profiles.json", "launcher_profiles_microsoft_store.json"])
@pytest.mark.parametrize(
    ("loader", "profile_key", "version_id"),
    [
        ("Forge", f"rtx-remix-forge-{MC_VERSION}", FORGE_PROFILE),
        ("NeoForge", f"rtx-remix-neoforge-{MC_VERSION}", NEOFORGE_PROFILE),
    ],
)
def test_microsoft_installer_profile_is_created_and_visible(
    tmp_path: Path, filename: str, loader: str, profile_key: str, version_id: str
):
    app_data = tmp_path / "AppData"
    profiles = app_data / ".minecraft" / filename
    profiles.parent.mkdir(parents=True)
    profiles.write_text(json.dumps({"profiles": {}, "version": 3}), encoding="utf-8")
    env = {**os.environ, "APPDATA": str(app_data)}
    harness = tmp_path / "harness.ps1"
    harness.write_text(HARNESS, encoding="ascii")

    result = subprocess.run(
        [
            "powershell",
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy",
            "Bypass",
            "-File",
            str(harness),
            "-Installer",
            str(INSTALLER),
            "-Loaded",
            str(tmp_path / "installer-functions.ps1"),
            "-Action",
            "LoaderProfile",
            "-Loader",
            loader,
        ],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
        env=env,
    )

    assert result.returncode == 0, result.stdout + result.stderr
    profile = json.loads(profiles.read_text(encoding="utf-8"))["profiles"][profile_key]
    assert profile["lastVersionId"] == version_id
    assert profile["name"] == f"NVIDIA RTX Remix for Minecraft ({loader})"
    assert profile["type"] == "custom"


@pytest.mark.parametrize(
    ("loader", "version_id"),
    [("Forge", FORGE_PROFILE), ("NeoForge", NEOFORGE_PROFILE)],
)
def test_existing_installer_profile_game_directory_is_used(tmp_path: Path, loader: str, version_id: str):
    app_data = tmp_path / "AppData"
    game_dir = tmp_path / "custom-forge-game"
    profiles = app_data / ".minecraft/launcher_profiles.json"
    profiles.parent.mkdir(parents=True)
    profiles.write_text(
        json.dumps(
            {
                "profiles": {
                    "custom-forge": {
                        "lastVersionId": version_id,
                        "gameDir": str(game_dir),
                    }
                }
            }
        ),
        encoding="utf-8",
    )
    env = {**os.environ, "APPDATA": str(app_data)}
    harness = tmp_path / "harness.ps1"
    harness.write_text(HARNESS, encoding="ascii")

    result = subprocess.run(
        [
            "powershell",
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy",
            "Bypass",
            "-File",
            str(harness),
            "-Installer",
            str(INSTALLER),
            "-Loaded",
            str(tmp_path / "installer-functions.ps1"),
            "-Action",
            "ProfileDir",
            "-Loader",
            loader,
        ],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
        env=env,
    )

    assert result.returncode == 0, result.stdout + result.stderr
    assert result.stdout.strip() == str(game_dir)


@pytest.mark.parametrize(
    ("loader", "version_id", "artifact", "url_version", "installer_arg"),
    [
        (
            "Forge",
            FORGE_PROFILE,
            f"forge-{MC_VERSION}-{FORGE_VERSION}-installer.jar",
            f"{MC_VERSION}-{FORGE_VERSION}",
            "--installClient",
        ),
        (
            "NeoForge",
            NEOFORGE_PROFILE,
            f"neoforge-{NEOFORGE_VERSION}-installer.jar",
            NEOFORGE_VERSION,
            "--install-client",
        ),
    ],
)
def test_microsoft_loader_downloads_verifies_and_runs_the_pinned_installer(
    tmp_path: Path,
    loader: str,
    version_id: str,
    artifact: str,
    url_version: str,
    installer_arg: str,
):
    app_data = tmp_path / "AppData"
    (app_data / ".minecraft").mkdir(parents=True)
    java = tmp_path / "java.cmd"
    java.write_text(
        f'@if not "%3"=="{installer_arg}" exit /b 9\r\n'
        f'@mkdir "%APPDATA%\\.minecraft\\versions\\{version_id}"\r\n'
        "@exit /b 0\r\n",
        encoding="ascii",
    )
    env = {**os.environ, "APPDATA": str(app_data)}
    harness = tmp_path / "harness.ps1"
    harness.write_text(HARNESS, encoding="ascii")

    result = subprocess.run(
        [
            "powershell",
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy",
            "Bypass",
            "-File",
            str(harness),
            "-Installer",
            str(INSTALLER),
            "-Loaded",
            str(tmp_path / "installer-functions.ps1"),
            "-Action",
            "InstallLoader",
            "-Loader",
            loader,
            "-JavaExe",
            str(java),
        ],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
        env=env,
    )

    assert result.returncode == 0, result.stdout + result.stderr
    assert f"/{url_version}/{artifact}" in result.stdout
    assert f"/{url_version}/{artifact}.sha256" in result.stdout
    assert (app_data / f".minecraft/versions/{version_id}").is_dir()


@pytest.mark.parametrize("loader", ["Forge", "NeoForge"])
def test_installer_loader_skips_old_java_and_uses_java_21(tmp_path: Path, loader: str):
    java17 = tmp_path / "java17.exe"
    java17.touch()
    managed = tmp_path / "managed"
    java21 = managed / "bin/java.exe"
    java21.parent.mkdir(parents=True)
    java21.touch()

    result = run_harness(
        tmp_path,
        "-Action",
        "ResolveJava",
        "-Root",
        str(managed),
        "-JavaExe",
        str(java17),
        "-Loader",
        loader,
    )

    assert result.returncode == 0, result.stdout + result.stderr
    assert str(java21) in result.stdout
    assert "java17" not in result.stdout


def test_uninstall_both_uses_each_launchers_detected_loader(tmp_path: Path):
    app_data = tmp_path / "AppData"
    (app_data / ".minecraft").mkdir(parents=True)
    env = {**os.environ, "APPDATA": str(app_data)}
    harness = tmp_path / "harness.ps1"
    harness.write_text(HARNESS, encoding="ascii")

    result = subprocess.run(
        [
            "powershell",
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy",
            "Bypass",
            "-File",
            str(harness),
            "-Installer",
            str(INSTALLER),
            "-Loaded",
            str(tmp_path / "installer-functions.ps1"),
            "-Action",
            "UninstallBoth",
            "-Root",
            str(tmp_path / "Prism"),
        ],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
        env=env,
    )

    assert result.returncode == 0, result.stdout + result.stderr
    assert "Removed: Prism/Fabric" in result.stdout
    assert "Removed: Microsoft/Forge" in result.stdout


@pytest.mark.parametrize(
    ("selected", "selected_key"),
    [
        ("Forge", f"rtx-remix-forge-{MC_VERSION}"),
        ("NeoForge", f"rtx-remix-neoforge-{MC_VERSION}"),
    ],
)
def test_loader_switch_removes_only_other_managed_microsoft_profiles(tmp_path: Path, selected: str, selected_key: str):
    app_data = tmp_path / "AppData"
    profiles = app_data / ".minecraft/launcher_profiles.json"
    profiles.parent.mkdir(parents=True)
    profiles.write_text(
        json.dumps(
            {
                "profiles": {
                    f"fabric-loader-{MC_VERSION}": {
                        "name": "NVIDIA RTX Remix for Minecraft",
                        "lastVersionId": FABRIC_PROFILE,
                    },
                    "custom-fabric": {
                        "name": "My Fabric",
                        "lastVersionId": FABRIC_PROFILE,
                    },
                    f"rtx-remix-forge-{MC_VERSION}": {
                        "name": "NVIDIA RTX Remix for Minecraft (Forge)",
                        "lastVersionId": FORGE_PROFILE,
                    },
                    f"rtx-remix-neoforge-{MC_VERSION}": {
                        "name": "NVIDIA RTX Remix for Minecraft (NeoForge)",
                        "lastVersionId": NEOFORGE_PROFILE,
                    },
                }
            }
        ),
        encoding="utf-8",
    )
    env = {**os.environ, "APPDATA": str(app_data)}
    harness = tmp_path / "harness.ps1"
    harness.write_text(HARNESS, encoding="ascii")

    result = subprocess.run(
        [
            "powershell",
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy",
            "Bypass",
            "-File",
            str(harness),
            "-Installer",
            str(INSTALLER),
            "-Loaded",
            str(tmp_path / "installer-functions.ps1"),
            "-Action",
            "RemoveOppositeProfile",
            "-Loader",
            selected,
        ],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
        env=env,
    )

    assert result.returncode == 0, result.stdout + result.stderr
    written = json.loads(profiles.read_text(encoding="utf-8"))["profiles"]
    assert f"fabric-loader-{MC_VERSION}" not in written
    assert "custom-fabric" in written
    assert selected_key in written
    other_key = f"rtx-remix-neoforge-{MC_VERSION}" if selected == "Forge" else f"rtx-remix-forge-{MC_VERSION}"
    assert other_key not in written


@pytest.mark.parametrize(
    ("filename", "loader"),
    [
        ("rtx-remix-renderer-0.1.0.jar", "Fabric"),
        ("rtx-remix-renderer-forge-0.1.0-all.jar", "Forge"),
        ("rtx-remix-renderer-neoforge-0.1.0.jar", "NeoForge"),
        ("rtx-remix-renderer-0.1.1-mc1.21.1-fabric-win64.jar", "Fabric"),
        ("rtx-remix-renderer-0.1.1-mc1.21.1-forge-arm64.jar", "Forge"),
        ("rtx-remix-renderer-0.1.1-mc1.21.1-neoforge-win64.jar", "NeoForge"),
        ("rtx-remix-renderer-0.1.1-mc1.21.1-fabric.jar", "Fabric"),
        ("rtx-remix-renderer-0.1.1-mc1.21.1-forge.jar", "Forge"),
        ("rtx-remix-renderer-0.1.1-mc1.21.1-neoforge.jar", "NeoForge"),
    ],
)
def test_legacy_loader_artifact_inference_handles_all_loaders(tmp_path: Path, filename: str, loader: str):
    result = run_harness(tmp_path, "-Action", "ArtifactLoader", "-Path", filename)
    assert result.returncode == 0, result.stdout + result.stderr
    assert result.stdout.strip() == loader


def test_published_artifact_inference_comes_from_the_project_catalog():
    text = INSTALLER.read_text(encoding="utf-8-sig")

    assert "$loader.PackagedArtifactPattern" in text
    assert "$script:ARCHITECTURES" in text
    assert "[regex]::Escape('-{architecture}')" in text
    assert "'^rtx-remix-renderer-.+-mc.+'" not in text
    assert "'-(?:win64|arm64)\\.jar$'" not in text


def test_migration_call_supports_the_loader_contract():
    text = INSTALLER.read_text(encoding="utf-8-sig")
    assert "-ModLoader $ModLoader" in text
    assert "-MinecraftVersion $script:MC_VERSION" in text
    assert "BuiltInPackName" not in text


def test_unattended_mode_requires_an_explicit_loader():
    result = subprocess.run(
        [
            "powershell",
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy",
            "Bypass",
            "-File",
            str(INSTALLER),
            "-Mode",
            "Install",
            "-Unattended",
            "-MinecraftVersion",
            MC_VERSION,
        ],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
    )
    assert result.returncode == 2
    assert "-ModLoader Fabric|Forge|NeoForge is required" in result.stderr


def test_unattended_mode_requires_an_explicit_minecraft_version():
    result = subprocess.run(
        [
            "powershell",
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy",
            "Bypass",
            "-File",
            str(INSTALLER),
            "-Mode",
            "Install",
            "-Unattended",
        ],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
    )
    assert result.returncode == 2
    assert f"-MinecraftVersion {'|'.join(PROJECT_STATE.available_versions)} is required" in result.stderr


def test_only_versions_with_staged_mods_are_available(tmp_path: Path):
    _, env = multi_version_release(tmp_path, "1.21.1")
    result = run_harness(tmp_path, "-Action", "Version", env=env)
    assert result.returncode == 0, result.stdout + result.stderr
    assert "Asked:" not in result.stdout
    assert "Selected: 1.21.1" in result.stdout
    assert "Available: 1.21.1" in result.stdout
    assert "1.20.1" not in result.stdout


def test_interactive_version_choice_is_shown_for_multiple_packaged_versions(tmp_path: Path):
    _, env = multi_version_release(tmp_path, "1.21.1", "1.20.1")
    result = run_harness(tmp_path, "-Action", "Version", env=env)
    assert result.returncode == 0, result.stdout + result.stderr
    assert "Asked:" in result.stdout
    assert "Which Minecraft version" in result.stdout
    assert "Selected: 1.21.1" in result.stdout
    assert "Available: 1.21.1,1.20.1" in result.stdout


def test_single_target_bundle_with_full_catalog_uses_jar_version(tmp_path: Path):
    _, env = multi_version_release(tmp_path)
    directory = tmp_path / "components" / "fabric"
    directory.mkdir(parents=True)
    (directory / "rtx-remix-renderer-fabric-mc1.20.1-build.jar").touch()
    result = run_harness(tmp_path, "-Action", "Version", env=env)
    assert result.returncode == 0, result.stdout + result.stderr
    assert "Asked:" not in result.stdout
    assert "Selected: 1.20.1" in result.stdout
    assert "Available: 1.20.1" in result.stdout
