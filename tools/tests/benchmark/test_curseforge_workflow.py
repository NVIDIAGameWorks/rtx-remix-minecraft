# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""The curseforge workflow: publishing a release uploads its loader JARs to the CurseForge project.

It is the one workflow that holds a secret, so the text checks keep the token inside the upload step of one job
and every action pinned by commit. The planning script is run for real against a release and a manifest written
for the test, because what it decides is what CurseForge shows for the file."""

import json
import re
import shutil
import subprocess
from collections.abc import Callable
from pathlib import Path

import pytest

from rtx_tools.benchmark import util

from .test_release_workflow import BUILD, _job, _lines, _run_bodies, _top_level_block, _uses

WORKFLOW = util.PROJECT_DIR / ".github" / "workflows" / "curseforge.yml"
PLANNER = util.PROJECT_DIR / ".github" / "scripts" / "plan-curseforge-upload.ps1"
SHELL = shutil.which("pwsh") or shutil.which("powershell")

MANIFEST = {
    "defaultMinecraftVersion": "1.21.1",
    "mod": {"id": "rtx-remix-renderer", "version": "0.2.0", "displayName": "RTX Remix for Minecraft"},
    "versions": {
        "1.21.1": {
            "minecraft": {"javaTarget": 21},
            "loaders": {
                "fabric": {"displayName": "Fabric"},
                "forge": {"displayName": "Forge"},
                "neoforge": {"displayName": "NeoForge"},
            },
        },
        "1.20.1": {"minecraft": {"javaTarget": 17}, "loaders": {"forge": {"displayName": "Forge"}}},
    },
}
JARS = [f"rtx-remix-renderer-0.2.0-mc1.21.1-{loader}.jar" for loader in ("fabric", "forge", "neoforge")]
OTHER_ASSETS = [
    "RTX-Remix-Materials-0.61.0.zip",
    "RTX-Remix-Showcase-World-v0.11.2.zip",
    "rtx-remix-renderer-mc1.21.1-0.2.0-202612211838-9ead8c2-installer.zip",
]

REPOSITORY = "NVIDIAGameWorks/rtx-remix-minecraft"
# Release notes open with what only applies to the GitHub release: where to download the installer and what each
# file is. The change sections follow under level-two headings.
PREAMBLE = (
    "RTX Remix for Minecraft 0.2.0, still a beta.\n\n"
    "**Install:**\n"
    "1. Download and unzip [`installer.zip`](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/releases/"
    "download/v0.2.0/installer.zip)\n"
    "2. Run `install.bat`\n\n"
    "**Release files:**\n| File | What it is |\n|---|---|\n| `installer.zip` | Start here. |\n\n"
)
SECTIONS = "## New\n- Forge and NeoForge. (#105)\n\n## Fixed\n- Water in a cauldron stays still. (#163)"
NOTES = PREAMBLE + SECTIONS
REFERENCE = (
    "Issue and pull request numbers refer to "
    "[github.com/NVIDIAGameWorks/rtx-remix-minecraft](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft)."
)

Plan = Callable[..., subprocess.CompletedProcess[str]]


def outputs(path: Path) -> dict[str, str]:
    """A GITHUB_OUTPUT file's values: `name=value` lines and `name<<delimiter` blocks."""
    values: dict[str, str] = {}
    lines = path.read_text(encoding="utf-8-sig").splitlines()
    index = 0
    while index < len(lines):
        block = re.fullmatch(r"(\w+)<<(\S+)", lines[index])
        if block:
            end = lines.index(block[2], index + 1)
            values[block[1]] = "\n".join(lines[index + 1 : end])
            index = end + 1
            continue
        name, _, value = lines[index].partition("=")
        values[name] = value
        index += 1
    return values


def powershell() -> str:
    if SHELL is None:
        pytest.skip("PowerShell runs the planning script")
    return SHELL


@pytest.fixture
def plan(tmp_path: Path) -> Plan:
    shell = powershell()

    def invoke(
        tag: str = "v0.2.0",
        *,
        assets: list[str] | None = None,
        draft: bool = False,
        prerelease: bool = False,
        body: str = NOTES,
        manifest: dict | None = None,
    ) -> subprocess.CompletedProcess[str]:
        release = {
            "isDraft": draft,
            "isPrerelease": prerelease,
            "body": body,
            "assets": [{"name": name} for name in (JARS + OTHER_ASSETS if assets is None else assets)],
        }
        (tmp_path / "release.json").write_text(json.dumps(release), encoding="utf-8")
        (tmp_path / "project-state.json").write_text(json.dumps(manifest or MANIFEST), encoding="utf-8")
        command = [
            shell,
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy",
            "Bypass",
            "-File",
            str(PLANNER),
            "-Tag",
            tag,
            "-ReleasePath",
            str(tmp_path / "release.json"),
            "-ProjectStatePath",
            str(tmp_path / "project-state.json"),
            "-Repository",
            REPOSITORY,
            "-GitHubOutput",
            str(tmp_path / "output.txt"),
        ]
        return subprocess.run(command, capture_output=True, encoding="utf-8", errors="replace", check=False)

    return invoke


def planned(result: subprocess.CompletedProcess[str], tmp_path: Path) -> dict[str, str]:
    assert result.returncode == 0, result.stdout + result.stderr
    return outputs(tmp_path / "output.txt")


def refused(result: subprocess.CompletedProcess[str], tmp_path: Path) -> str:
    assert result.returncode != 0, result.stdout
    assert not (tmp_path / "output.txt").exists(), "a refused release must plan nothing"
    return result.stdout + result.stderr


def test_a_release_plans_one_upload_per_loader(plan: Plan, tmp_path: Path):
    values = planned(plan(), tmp_path)

    assert json.loads(values["matrix"]) == {
        "include": [
            {
                "loader": "fabric",
                "file": "rtx-remix-renderer-0.2.0-mc1.21.1-fabric.jar",
                "displayName": "RTX Remix for Minecraft 0.2.0 (Fabric)",
                "gameVersions": "Minecraft 1.21:1.21.1,Fabric,Java 21,Client,Server",
                "relations": "fabric-api:requiredDependency",
            },
            {
                "loader": "forge",
                "file": "rtx-remix-renderer-0.2.0-mc1.21.1-forge.jar",
                "displayName": "RTX Remix for Minecraft 0.2.0 (Forge)",
                "gameVersions": "Minecraft 1.21:1.21.1,Forge,Java 21,Client,Server",
                "relations": "",
            },
            {
                "loader": "neoforge",
                "file": "rtx-remix-renderer-0.2.0-mc1.21.1-neoforge.jar",
                "displayName": "RTX Remix for Minecraft 0.2.0 (NeoForge)",
                "gameVersions": "Minecraft 1.21:1.21.1,NeoForge,Java 21,Client,Server",
                "relations": "",
            },
        ]
    }
    assert values["releaseType"] == "release"


def test_a_tag_qualified_by_minecraft_version_plans_that_target(plan: Plan, tmp_path: Path):
    values = planned(plan("mc/1.20.1/v0.2.0", assets=["rtx-remix-renderer-0.2.0-mc1.20.1-forge.jar"]), tmp_path)

    assert json.loads(values["matrix"])["include"] == [
        {
            "loader": "forge",
            "file": "rtx-remix-renderer-0.2.0-mc1.20.1-forge.jar",
            "displayName": "RTX Remix for Minecraft 0.2.0 (Forge)",
            "gameVersions": "Minecraft 1.20:1.20.1,Forge,Java 17,Client,Server",
            "relations": "",
        }
    ]


def test_a_prerelease_is_uploaded_as_beta(plan: Plan, tmp_path: Path):
    assert planned(plan(prerelease=True), tmp_path)["releaseType"] == "beta"


def test_the_changelog_is_the_change_sections_without_the_github_preamble(plan: Plan, tmp_path: Path):
    changelog = planned(plan(), tmp_path)["changelog"]

    assert changelog == f"{SECTIONS}\n\n{REFERENCE}"
    assert "releases/download" not in changelog
    assert "install.bat" not in changelog


def test_notes_with_windows_line_endings_give_the_same_changelog(plan: Plan, tmp_path: Path):
    changelog = planned(plan(body=NOTES.replace("\n", "\r\n")), tmp_path)["changelog"]

    assert changelog == f"{SECTIONS}\n\n{REFERENCE}"


def test_notes_without_a_section_heading_are_the_whole_changelog(plan: Plan, tmp_path: Path):
    notes = "A maintenance release.\n\n### Fixed\n\n- One thing.\n#105 is not a heading"

    assert planned(plan(body=notes), tmp_path)["changelog"] == f"{notes}\n\n{REFERENCE}"


def test_the_notes_cannot_set_another_value(plan: Plan, tmp_path: Path):
    notes = "## Added\n- Forge and NeoForge.\nmatrix=overwritten\nreleaseType=alpha"

    values = planned(plan(body=notes), tmp_path)

    assert values["changelog"] == f"{notes}\n\n{REFERENCE}"
    assert values["releaseType"] == "release"
    assert len(json.loads(values["matrix"])["include"]) == 3


def test_a_release_without_notes_has_an_empty_changelog(plan: Plan, tmp_path: Path):
    assert planned(plan(body=""), tmp_path)["changelog"] == ""


def test_a_draft_is_refused(plan: Plan, tmp_path: Path):
    assert "draft" in refused(plan(draft=True), tmp_path)


def test_a_release_missing_a_loader_jar_is_refused(plan: Plan, tmp_path: Path):
    message = refused(plan(assets=JARS[:2] + OTHER_ASSETS), tmp_path)

    assert "rtx-remix-renderer-0.2.0-mc1.21.1-neoforge.jar" in message


def test_a_tag_that_disagrees_with_the_manifest_version_is_refused(plan: Plan, tmp_path: Path):
    message = refused(plan("v0.3.0"), tmp_path)

    assert "0.3.0" in message
    assert "0.2.0" in message


@pytest.mark.parametrize("tag", ["0.2.0", "release-0.2.0", "mc/1.21.1/0.2.0", "mc//v0.2.0", "v0.2.0/extra"])
def test_a_tag_that_is_not_a_release_tag_is_refused(plan: Plan, tmp_path: Path, tag: str):
    assert tag in refused(plan(tag), tmp_path)


def test_a_minecraft_version_the_manifest_does_not_declare_is_refused(plan: Plan, tmp_path: Path):
    assert "1.19.4" in refused(plan("mc/1.19.4/v0.2.0"), tmp_path)


def test_the_repository_manifest_plans_every_declared_loader(plan: Plan, tmp_path: Path):
    manifest = json.loads((util.PROJECT_DIR / "project-state.json").read_text(encoding="utf-8"))
    version = manifest["mod"]["version"]
    minecraft = manifest["defaultMinecraftVersion"]
    loaders = list(manifest["versions"][minecraft]["loaders"])
    assets = [f"{manifest['mod']['id']}-{version}-mc{minecraft}-{loader}.jar" for loader in loaders]

    values = planned(plan(f"v{version}", assets=assets, manifest=manifest), tmp_path)

    include = json.loads(values["matrix"])["include"]
    assert [entry["loader"] for entry in include] == loaders
    assert [entry["file"] for entry in include] == assets


def text() -> str:
    return WORKFLOW.read_text(encoding="utf-8")


def test_it_runs_when_a_release_is_published_or_from_the_button():
    on = _top_level_block(_lines(WORKFLOW), "on")

    assert [line for line in on if re.match(r"^  \S", line)] == ["  release:", "  workflow_dispatch:"]
    assert "    types: [published]" in on
    assert "      tag:" in on
    assert "      hold:" in on


def test_every_action_is_pinned_by_sha():
    uses = [line for line in _lines(WORKFLOW) if re.match(r"^\s*(?:-\s+)?uses:", line)]
    pinned = {match["action"]: match["sha"] for match in _uses(uses)}

    assert len(uses) == len(_uses(uses)), uses
    assert set(pinned) == {"actions/checkout", "itsmeow/curseforge-upload"}
    assert pinned["actions/checkout"] == {m["action"]: m["sha"] for m in _uses(_lines(BUILD))}["actions/checkout"]


def test_no_job_can_write_to_the_repository():
    lines = _lines(WORKFLOW)

    assert "permissions: {}" in lines
    assert "      contents: read" in _job("plan", WORKFLOW)
    assert "      contents: read" in _job("upload", WORKFLOW)
    assert [line for line in lines if re.match(r"^\s+[\w-]+: write\s*$", line)] == []
    assert text().count("persist-credentials: false") == 1


def test_only_the_upload_step_reads_the_token():
    upload = _job("upload", WORKFLOW)
    secrets = [line for line in _lines(WORKFLOW) if "secrets." in line]
    action = next(i for i, line in enumerate(upload) if "itsmeow/curseforge-upload@" in line)

    assert secrets == ["          token: ${{ secrets.CURSEFORGE_API_TOKEN }}"]
    assert secrets[0] in upload[action:]
    # The organization has no deployment environments, so a job that named one could not start.
    assert [line for line in _lines(WORKFLOW) if re.match(r"^\s+environment:", line)] == []
    assert "cache" not in text().lower()


def test_no_run_script_expands_an_expression():
    bodies = _run_bodies(_lines(WORKFLOW))

    assert len(bodies) >= 4, bodies
    assert [body for body in bodies if "${{" in body] == []


def test_a_fork_never_uploads():
    plan_job = _job("plan", WORKFLOW)
    upload = _job("upload", WORKFLOW)

    assert "    if: github.repository == 'NVIDIAGameWorks/rtx-remix-minecraft'" in plan_job
    assert "    needs: plan" in upload


def test_the_plan_reads_the_manifest_of_the_released_commit():
    plan_job = "\n".join(_job("plan", WORKFLOW))

    assert 'gh release view "$RELEASE_TAG" --repo "$GITHUB_REPOSITORY"' in plan_job
    assert '-f ref="refs/tags/$RELEASE_TAG"' in plan_job
    assert "plan-curseforge-upload.ps1" in plan_job
    assert "-Repository $env:GITHUB_REPOSITORY" in plan_job
    assert "RELEASE_TAG: ${{ github.event.release.tag_name || inputs.tag }}" in text()


def test_the_jar_is_cleaned_and_checked_before_it_is_uploaded():
    upload = _job("upload", WORKFLOW)
    joined = "\n".join(upload)
    download = next(i for i, line in enumerate(upload) if 'gh release download "$RELEASE_TAG"' in line)
    remove = next(i for i, line in enumerate(upload) if "crashpad_handler" in line and "grep" in line)
    check = next(i for i, line in enumerate(upload) if "exe|bat" in line)
    action = next(i for i, line in enumerate(upload) if "itsmeow/curseforge-upload@" in line)

    assert download < remove < check < action
    assert "exit 1" in [line.strip() for line in upload[check:action]]
    assert "      fail-fast: false" in upload
    assert "      matrix: ${{ fromJSON(needs.plan.outputs.matrix) }}" in upload
    assert "          file_path: upload/${{ matrix.file }}" in upload
    assert "          game_versions: ${{ matrix.gameVersions }}" in upload
    assert "          changelog: ${{ needs.plan.outputs.changelog }}" in upload
    assert "          release_type: ${{ needs.plan.outputs.releaseType }}" in upload
    assert "          manual_release: ${{ inputs.hold || false }}" in upload
    assert "zip -q -d" in joined
