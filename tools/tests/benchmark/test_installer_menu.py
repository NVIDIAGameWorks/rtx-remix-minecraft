# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""What a player sees running packaging/installer.ps1 from its menu, under Windows PowerShell 5.1 as
packaging/install.bat runs it.

With the mod in one launcher, the main menu puts Upgrade or Repair first, and both keep that launcher without asking.
Install asks, so it is the way into the other launcher, and the menu and the run both have to say so.

A double-clicked install.bat owns its console window, which closes when the installer exits. A run that started from
the menu therefore waits for a key first, or its result and any error vanish with the window."""

import os
import re
import subprocess
from pathlib import Path

import pytest
from conftest import write_default_version_release_state

from rtx_tools import loader_registry
from rtx_tools.benchmark import util

pytestmark = pytest.mark.skipif(os.name != "nt", reason="Windows PowerShell runs the installer")

INSTALLER = util.PROJECT_DIR / "packaging" / "installer.ps1"
PROJECT_STATE = loader_registry.load_registry()
HELD = "Window held"
QUEUED = "Queued key read"
ANSI = re.compile(r"\x1b\[[0-9;?]*[A-Za-z]")
# Loads the installer's constants and functions without its entry point, gives the mod an older build in each launcher
# named in -Installed, and runs one step: Upgrade and Install select the launcher as those modes do, printing any
# question asked as "Asked: <title>" and the pick, and MainMenu prints its header, each main-menu item as
# "Item: <label> | <hint>", and "Disabled: <label>" for each item it greys out; with -TwoJars the download holds two mod
# JARs. DistJar points the installer at -Dist and prints the JAR Get-DistModJar finds, or "Error: <message>".
# -NoPrism and -NoMs leave Prism or the Microsoft launcher uninstalled. Run runs the entry point with -Mode, as an
# interactive console would: the menu answers -Choice, the chosen
# mode ends as -Outcome says (ok, fail, or throw), the console holds -Queued keys typed ahead, each read of one prints
# QUEUED, and a wait for a fresh key prints HELD.
HARNESS = r"""
param([string]$Installer, [string]$Loaded, [string]$Action, [string]$Installed,
  [switch]$NoPrism, [switch]$NoMs, [string]$Mode, [string]$MinecraftVersion,
  [string]$ModLoader, [switch]$Unattended, [string]$Choice, [string]$Outcome, [int]$Queued,
      [switch]$TwoJars, [string]$Dist)
$ast = [System.Management.Automation.Language.Parser]::ParseFile($Installer, [ref]$null, [ref]$null)
$entryPoint = $ast.EndBlock.Statements[-1]
if ($entryPoint -isnot [System.Management.Automation.Language.TryStatementAst]) {
    throw 'installer.ps1 no longer ends with its entry point'
}
$start = $ast.ParamBlock.Extent.EndOffset
$body = $ast.Extent.Text.Substring($start, $entryPoint.Extent.StartOffset - $start)
[IO.File]::WriteAllText($Loaded, $body, [Text.UTF8Encoding]::new($true))
. $Loaded
$mods = @{}
foreach ($launcher in ($Installed -split ',' | Where-Object { $_ })) {
    $mods[$launcher] = 'rtx-remix-renderer-0.0.1.jar'
}
$launchers = [pscustomobject]@{ HasPrism = -not $NoPrism; HasMs = -not $NoMs }
function Invoke-Menu {
    param([string]$Title, [array]$Items, [string]$Footer)
    Write-Host "Asked: $Title"
    return $Items[0].Value
}
switch ($Action) {
    'Upgrade' {
        $detected = [pscustomobject]@{ ModInstalled = $mods }
        $picked = Select-Launcher -State $launchers -DetectedState $detected -BiasToInstalledLauncher
        Write-Host "Picked: $picked"
    }
    'Install' {
        Write-Host "Picked: $(Select-Launcher -State $launchers)"
    }
    'MainMenu' {
        $script:packages = @{
            Fabric = 'rtx-remix-renderer-0.0.2.jar'
            Forge = 'rtx-remix-renderer-forge-0.0.2.jar'
        }
        if ($TwoJars) { $script:packages[$ModLoader] = '(ambiguous, see Install)' }
        $script:loaders = @{}
        foreach ($launcher in $mods.Keys) {
            $script:loaders[$launcher] = if ($ModLoader) { $ModLoader } else { 'Fabric' }
        }
        function Get-DetectedState {
            [pscustomobject]@{
                ModInstalled = $mods; ModLoaders = $script:loaders
                ModPackage = '(loader-specific)'; ModPackages = $script:packages
                HasPrism = $launchers.HasPrism; HasMs = $launchers.HasMs
            }
        }
        function Write-DetectedStateBlock { param([pscustomobject]$State) }
        function Write-Banner { param([string]$Title, [string]$Subtitle) }
        function Invoke-Menu {
            param([string]$Title, [array]$Items, [string]$Footer, [scriptblock]$Header)
            if ($Header) { & $Header }
            foreach ($item in $Items) {
                Write-Host "Item: $($item.Label) | $($item.Hint)"
                if ($item.PSObject.Properties['Disabled'] -and $item.Disabled) { Write-Host "Disabled: $($item.Label)" }
            }
        }
        $null = Show-MainMenu
    }
    'DistJar' {
        $script:SCRIPT_DIR = $Dist
        $env:RTXREMIX_PROJECT_STATE = Join-Path $Dist 'project-state.json'
        Initialize-LoaderCatalog
        try {
            Write-Host "Found: $(Get-DistModJar -ModLoader $ModLoader)"
        } catch {
            Write-Host "Error: $($_.Exception.Message)"
        }
    }
    'Run' {
        function Test-InteractiveHost { return $true }
        function Show-MainMenu { return $Choice }
        function Invoke-InstallOrUpgrade {
            param([string]$PreferredLauncher, [string]$PreferredModLoader, [switch]$Unattended, [string]$Mode)
            switch ($Outcome) {
                'ok' { return 0 }
                'fail' { Write-Err 'Close this window and start install.bat by double-clicking it.'; return 1 }
                'throw' { throw 'Download failed.' }
            }
        }
        $script:queuedKeys = $Queued
        function Test-KeyAvailable { return $script:queuedKeys -gt 0 }
        function Read-KeyRaw {
            if ($script:queuedKeys -gt 0) {
                $script:queuedKeys--
                Write-Host 'Queued key read'
            } else {
                Write-Host 'Window held'
            }
            return [ConsoleKeyInfo]::new([char]13, [ConsoleKey]::Enter, $false, $false, $false)
        }
        . ([scriptblock]::Create($entryPoint.Extent.Text))
    }
    default { throw "Unknown action: $Action" }
}
"""


def run_harness(tmp_path: Path, *arguments: str) -> subprocess.CompletedProcess[str]:
    harness = tmp_path / "harness.ps1"
    harness.write_text(HARNESS, encoding="ascii")
    command = [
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
    ]
    return subprocess.run(command, capture_output=True, encoding="utf-8", errors="replace", check=False)


def run_step(tmp_path: Path, action: str, installed: str, *, prism: bool = True, ms: bool = True) -> str:
    arguments = ["-Action", action, "-Installed", installed]
    if not prism:
        arguments.append("-NoPrism")
    if not ms:
        arguments.append("-NoMs")
    result = run_harness(tmp_path, *arguments)
    assert result.returncode == 0, result.stdout + result.stderr
    assert not result.stderr
    # The menu enters the alternate screen first, so its escape sequence prefixes the first line.
    return ANSI.sub("", result.stdout)


@pytest.mark.parametrize(
    ("installed", "prism", "other"),
    [
        ("Microsoft", False, "Prism"),
        ("Microsoft", True, "Prism"),
        ("Prism", True, "the Microsoft launcher"),
    ],
)
def test_upgrade_keeps_the_launcher_with_the_mod_and_says_how_to_reach_the_other(
    tmp_path: Path, installed: str, prism: bool, other: str
):
    output = run_step(tmp_path, "Upgrade", installed, prism=prism)
    assert f"Picked: {installed}" in output.splitlines()
    assert any(f"install into {other} instead" in line and "choose Install" in line for line in output.splitlines())


@pytest.mark.parametrize(
    ("installed", "prism", "other"),
    [
        ("Microsoft", False, "Prism"),
        ("Microsoft", True, "Prism"),
        ("Prism", True, "the Microsoft launcher"),
    ],
)
def test_the_menu_offers_install_as_the_way_into_the_other_launcher(
    tmp_path: Path, installed: str, prism: bool, other: str
):
    output = run_step(tmp_path, "MainMenu", installed, prism=prism)
    items = [line for line in output.splitlines() if line.startswith("Item: ")]
    assert items[0].startswith("Item: Upgrade |")
    assert f"Item: Install | choose the launcher, e.g. to use {other} instead" in items


def test_with_only_the_microsoft_launcher_install_still_offers_to_download_prism(tmp_path: Path):
    output = run_step(tmp_path, "Install", "Microsoft", prism=False)
    assert any(line.startswith("Asked:") and "install Prism portable" in line for line in output.splitlines())


@pytest.mark.parametrize("action", ["Install", "Upgrade"])
def test_with_prism_and_no_microsoft_launcher_the_installer_uses_prism_without_asking(tmp_path: Path, action: str):
    output = run_step(tmp_path, action, "Prism", ms=False)
    assert "Picked: Prism" in output.splitlines()
    assert "Asked:" not in output
    assert "install into" not in output


def test_with_prism_and_no_microsoft_launcher_the_menu_says_what_the_microsoft_launcher_needs(tmp_path: Path):
    # Install cannot offer a launcher that is not there, so the hint says what it does instead and how to change that.
    items = run_step(tmp_path, "MainMenu", "Prism", ms=False).splitlines()
    assert "Item: Install | reinstall into Prism; for the Microsoft launcher, install and start it first" in items


@pytest.mark.parametrize("mod_loader", [loader.display_name for loader in PROJECT_STATE.loaders])
def test_a_download_with_two_mod_jars_says_so_and_how_to_fix_it(tmp_path: Path, mod_loader: str):
    # Extracting a newer download over an older one leaves two JARs in components\. Saying none were found sends
    # the player looking for a missing file; the fix is an empty folder.
    output = run_harness(tmp_path, "-Action", "MainMenu", "-Installed", "", "-ModLoader", mod_loader, "-TwoJars")
    assert output.returncode == 0, output.stdout + output.stderr
    lines = ANSI.sub("", output.stdout).splitlines()
    text = " ".join(lines)
    assert "No component JAR found" not in text
    assert "More than one component JAR is in" in text
    assert "Extract the download into an empty folder and run the installer again." in text
    assert "Item: Install | more than one mod component in components\\" in lines
    assert "Disabled: Install" in lines


@pytest.mark.parametrize("mod_loader", [loader.display_name for loader in PROJECT_STATE.loaders])
def test_get_dist_mod_jar_names_both_jars_and_the_fix(tmp_path: Path, mod_loader: str):
    mods = tmp_path / "dist" / "components" / mod_loader.lower()
    mods.mkdir(parents=True)
    write_default_version_release_state(tmp_path / "dist" / "project-state.json")
    older, newer = "rtx-remix-renderer-0.1.0-1-aaaaaaa-win64.jar", "rtx-remix-renderer-0.1.0-2-bbbbbbb-win64.jar"
    for name in (older, newer):
        (mods / name).write_bytes(b"PK")
    result = run_harness(tmp_path, "-Action", "DistJar", "-Dist", str(tmp_path / "dist"), "-ModLoader", mod_loader)
    assert result.returncode == 0, result.stdout + result.stderr
    error = next(line for line in result.stdout.splitlines() if line.startswith("Error: "))
    assert older in error and newer in error
    assert "Extract the download into an empty folder and run the installer again." in error
    assert "dist pipeline" not in error


def test_the_menu_install_item_asks_for_the_launcher_when_both_have_the_mod(tmp_path: Path):
    items = run_step(tmp_path, "MainMenu", "Microsoft,Prism").splitlines()
    assert "Item: Install | choose the launcher" in items


@pytest.mark.parametrize(("outcome", "code"), [("ok", 0), ("fail", 1), ("throw", 1)])
def test_a_run_chosen_from_the_menu_waits_for_a_key_before_its_window_closes(tmp_path: Path, outcome: str, code: int):
    result = run_harness(tmp_path, "-Action", "Run", "-Choice", "Install", "-Outcome", outcome)
    assert result.returncode == code, result.stdout + result.stderr
    assert "Press any key to close this window." in result.stdout
    assert result.stdout.index("Press any key") < result.stdout.index(HELD)


def test_keys_typed_ahead_do_not_close_the_window(tmp_path: Path):
    # A key pressed during a download, or the Enter after a y/n answer, is still in the console's buffer when the run
    # ends. The wait discards those first and then needs a fresh key.
    result = run_harness(tmp_path, "-Action", "Run", "-Choice", "Install", "-Outcome", "ok", "-Queued", "2")
    assert result.returncode == 0, result.stdout + result.stderr
    assert result.stdout.count(QUEUED) == 2
    assert result.stdout.rindex(QUEUED) < result.stdout.index("Press any key") < result.stdout.index(HELD)


def test_quitting_the_menu_closes_without_waiting(tmp_path: Path):
    result = run_harness(tmp_path, "-Action", "Run", "-Choice", "Quit", "-Outcome", "ok", "-Queued", "1")
    assert result.returncode == 0, result.stdout + result.stderr
    assert HELD not in result.stdout
    assert QUEUED not in result.stdout


@pytest.mark.parametrize("unattended", [False, True])
def test_a_run_given_its_mode_does_not_wait(tmp_path: Path, unattended: bool):
    arguments = ["-Action", "Run", "-Mode", "Install", "-Outcome", "ok", "-Queued", "1"]
    if unattended:
        arguments += [
            "-Unattended",
            "-MinecraftVersion",
            PROJECT_STATE.minecraft_version,
            "-ModLoader",
            "Fabric",
        ]
    result = run_harness(tmp_path, *arguments)
    assert result.returncode == 0, result.stdout + result.stderr
    assert HELD not in result.stdout
    assert QUEUED not in result.stdout
