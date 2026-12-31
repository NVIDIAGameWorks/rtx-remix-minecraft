# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""The curseforge workflow: publishing a release uploads its loader JARs to the CurseForge project.

A release JAR holds the runtime for both architectures and is larger than CurseForge takes, so each loader goes up
as two files: the x64 copy as the file CurseForge's app installs, and the ARM64 copy as an additional file under it.

It is the one workflow that holds a secret, so the text checks keep the token inside the upload step of one job,
write access inside the one job that stages a draft, and every action pinned by commit. The planning
script is run for real against a release and a manifest written for the test, because what it decides is what
CurseForge shows for the file. So is the script that turns the planned game versions into CurseForge's ids,
against a version list written for the test."""

import json
import re
import shutil
import subprocess
from collections.abc import Callable
from pathlib import Path

import pytest

from rtx_tools.benchmark import util

from .test_release_workflow import BUILD, RELEASE, _job, _lines, _run_bodies, _top_level_block, _uses

WORKFLOW = util.PROJECT_DIR / ".github" / "workflows" / "curseforge.yml"
PLANNER = util.PROJECT_DIR / ".github" / "scripts" / "plan-curseforge-upload.ps1"
RESOLVER = util.PROJECT_DIR / ".github" / "scripts" / "resolve-curseforge-versions.ps1"
SHELL = shutil.which("pwsh") or shutil.which("powershell")

MANIFEST = {
    "defaultMinecraftVersion": "1.21.1",
    "architectures": ["win64", "arm64"],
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
# Each release asset has its own API URL; the plan hands it on so the upload fetches that asset and no other.
ASSET_URL = f"https://api.github.com/repos/{REPOSITORY}/releases/assets/"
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

# CurseForge lists every game version of every kind in one array, each under a version type. Bukkit reuses
# Minecraft's version names, which is why the planner names the type of the Minecraft version it asks for.
VERSION_TYPES = [
    {"id": 1, "name": "Bukkit", "slug": "bukkit"},
    {"id": 2, "name": "Java", "slug": "java"},
    {"id": 68441, "name": "Modloader", "slug": "modloader"},
    {"id": 75208, "name": "Environment", "slug": "environment"},
    {"id": 77784, "name": "Minecraft 1.21", "slug": "minecraft-1-21"},
]
VERSIONS = [
    {"id": 500, "gameVersionTypeID": 1, "name": "1.21.1", "slug": "1-21-1"},
    {"id": 11779, "gameVersionTypeID": 77784, "name": "1.21.1", "slug": "1-21-1"},
    {"id": 7498, "gameVersionTypeID": 68441, "name": "Forge", "slug": "forge"},
    {"id": 7499, "gameVersionTypeID": 68441, "name": "Fabric", "slug": "fabric"},
    {"id": 10150, "gameVersionTypeID": 68441, "name": "NeoForge", "slug": "neoforge"},
    {"id": 11135, "gameVersionTypeID": 2, "name": "Java 21", "slug": "java-21"},
    {"id": 9638, "gameVersionTypeID": 75208, "name": "Client", "slug": "client"},
    {"id": 9639, "gameVersionTypeID": 75208, "name": "Server", "slug": "server"},
]
NEOFORGE_TAGS = "Minecraft 1.21:1.21.1,NeoForge,Java 21,Client,Server"

Plan = Callable[..., subprocess.CompletedProcess[str]]
Resolve = Callable[..., subprocess.CompletedProcess[str]]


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
        allow_draft: bool = False,
    ) -> subprocess.CompletedProcess[str]:
        release = {
            "isDraft": draft,
            "isPrerelease": prerelease,
            "body": body,
            "assets": [
                {"name": name, "apiUrl": f"{ASSET_URL}{1000 + index}"}
                for index, name in enumerate(JARS + OTHER_ASSETS if assets is None else assets)
            ],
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
        if allow_draft:
            command.append("-AllowDraft")
        return subprocess.run(command, capture_output=True, encoding="utf-8", errors="replace", check=False)

    return invoke


def planned(result: subprocess.CompletedProcess[str], tmp_path: Path) -> dict[str, str]:
    assert result.returncode == 0, result.stdout + result.stderr
    return outputs(tmp_path / "output.txt")


def refused(result: subprocess.CompletedProcess[str], tmp_path: Path) -> str:
    assert result.returncode != 0, result.stdout
    assert not (tmp_path / "output.txt").exists(), "a refused release must plan nothing"
    return result.stdout + result.stderr


@pytest.fixture
def resolve(tmp_path: Path) -> Resolve:
    shell = powershell()

    def invoke(
        requested: str = NEOFORGE_TAGS, *, versions: object = VERSIONS, version_types: object = VERSION_TYPES
    ) -> subprocess.CompletedProcess[str]:
        (tmp_path / "versions.json").write_text(json.dumps(versions), encoding="utf-8")
        (tmp_path / "version-types.json").write_text(json.dumps(version_types), encoding="utf-8")
        command = [
            shell,
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy",
            "Bypass",
            "-File",
            str(RESOLVER),
            "-Requested",
            requested,
            "-VersionsPath",
            str(tmp_path / "versions.json"),
            "-VersionTypesPath",
            str(tmp_path / "version-types.json"),
            "-GitHubOutput",
            str(tmp_path / "output.txt"),
        ]
        return subprocess.run(command, capture_output=True, encoding="utf-8", errors="replace", check=False)

    return invoke


def test_every_planned_game_version_resolves_to_its_one_id(resolve: Resolve, tmp_path: Path):
    assert planned(resolve(), tmp_path)["ids"] == "11779,10150,11135,9638,9639"


def test_a_game_version_curseforge_does_not_list_stops_the_upload(resolve: Resolve, tmp_path: Path):
    without_neoforge = [version for version in VERSIONS if version["name"] != "NeoForge"]

    assert "'NeoForge'" in refused(resolve(versions=without_neoforge), tmp_path)


def test_a_game_version_name_listed_twice_stops_the_upload(resolve: Resolve, tmp_path: Path):
    message = refused(resolve("1.21.1,NeoForge"), tmp_path)

    assert "'1.21.1'" in message
    assert "500 (Bukkit)" in message
    assert "11779 (Minecraft 1.21)" in message


def test_a_version_type_curseforge_does_not_list_stops_the_upload(resolve: Resolve, tmp_path: Path):
    assert "'Minecraft 1.22'" in refused(resolve("Minecraft 1.22:1.21.1,NeoForge"), tmp_path)


def test_a_list_of_one_version_is_still_a_list(resolve: Resolve, tmp_path: Path):
    assert planned(resolve("Bukkit:1.21.1", versions=VERSIONS[:1]), tmp_path)["ids"] == "500"


def test_a_reply_that_is_not_a_version_list_stops_the_upload(resolve: Resolve, tmp_path: Path):
    refused(resolve(versions={"errorCode": 403, "errorMessage": "Forbidden"}), tmp_path)


def test_the_planner_writes_game_versions_the_resolver_reads(plan: Plan, resolve: Resolve, tmp_path: Path):
    include = json.loads(planned(plan(), tmp_path)["matrix"])["include"]
    (tmp_path / "output.txt").unlink()

    for entry in include:
        ids = planned(resolve(entry["gameVersions"]), tmp_path)["ids"].split(",")
        (tmp_path / "output.txt").unlink()
        assert len(ids) == len(entry["gameVersions"].split(",")), entry


def split(loader: str, name: str, minecraft: str = "1.21.1") -> dict[str, str]:
    """What the plan says about a loader's two CurseForge files, each named for the runtime it keeps."""
    stem = f"rtx-remix-renderer-0.2.0-mc{minecraft}-{loader}"
    return {
        "mainArchitecture": "win64",
        "mainFile": f"{stem}-win64.jar",
        "mainDisplayName": f"RTX Remix for Minecraft 0.2.0 ({name}, x64)",
        "additionalArchitecture": "arm64",
        "additionalFile": f"{stem}-arm64.jar",
        "additionalDisplayName": f"RTX Remix for Minecraft 0.2.0 ({name}, ARM64)",
    }


def test_a_release_plans_one_upload_per_loader(plan: Plan, tmp_path: Path):
    values = planned(plan(), tmp_path)

    assert json.loads(values["matrix"]) == {
        "include": [
            {
                "loader": "fabric",
                "file": "rtx-remix-renderer-0.2.0-mc1.21.1-fabric.jar",
                "assetUrl": f"{ASSET_URL}1000",
                "gameVersions": "Minecraft 1.21:1.21.1,Fabric,Java 21,Client,Server",
                "relations": "fabric-api:requiredDependency",
                **split("fabric", "Fabric"),
            },
            {
                "loader": "forge",
                "file": "rtx-remix-renderer-0.2.0-mc1.21.1-forge.jar",
                "assetUrl": f"{ASSET_URL}1001",
                "gameVersions": "Minecraft 1.21:1.21.1,Forge,Java 21,Client,Server",
                "relations": "",
                **split("forge", "Forge"),
            },
            {
                "loader": "neoforge",
                "file": "rtx-remix-renderer-0.2.0-mc1.21.1-neoforge.jar",
                "assetUrl": f"{ASSET_URL}1002",
                "gameVersions": "Minecraft 1.21:1.21.1,NeoForge,Java 21,Client,Server",
                "relations": "",
                **split("neoforge", "NeoForge"),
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
            "assetUrl": f"{ASSET_URL}1000",
            "gameVersions": "Minecraft 1.20:1.20.1,Forge,Java 17,Client,Server",
            "relations": "",
            **split("forge", "Forge", minecraft="1.20.1"),
        }
    ]


@pytest.mark.parametrize(
    ("architectures", "declared"),
    [(["win64"], "win64"), (["arm64", "win64", "x86"], "arm64, win64, x86"), ([], "none"), (None, "none")],
    ids=["one architecture", "a third architecture", "an empty list", "none declared"],
)
def test_a_release_built_for_other_architectures_is_refused(
    plan: Plan, tmp_path: Path, architectures: list | None, declared: str
):
    # The upload job has one step for the x64 file and one for the ARM64 file under it, so a release built for
    # anything else has a runtime no step would upload, or lacks one a step expects.
    manifest = {key: value for key, value in MANIFEST.items() if key != "architectures"}
    if architectures is not None:
        manifest["architectures"] = architectures

    message = refused(plan(manifest=manifest), tmp_path)

    assert f"declares the architectures {declared} in its project-state.json" in message
    assert "planned for exactly arm64 and win64" in message


def test_the_order_architectures_are_declared_in_does_not_choose_the_main_file(plan: Plan, tmp_path: Path):
    include = json.loads(planned(plan(manifest={**MANIFEST, "architectures": ["arm64", "win64"]}), tmp_path)["matrix"])[
        "include"
    ]

    assert [entry["mainArchitecture"] for entry in include] == ["win64"] * 3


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


@pytest.mark.parametrize(
    "notes",
    [PREAMBLE.rstrip(), PREAMBLE.replace("**Install:**", "## Install") + SECTIONS],
    ids=["no section heading", "installer steps under a heading"],
)
def test_a_changelog_that_would_carry_a_download_link_is_refused(plan: Plan, tmp_path: Path, notes: str):
    assert "releases/download/v0.2.0/installer.zip" in refused(plan(body=notes), tmp_path)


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


def test_a_draft_is_planned_for_a_run_that_may_upload_one(plan: Plan, tmp_path: Path):
    include = json.loads(planned(plan(draft=True, allow_draft=True), tmp_path)["matrix"])["include"]

    assert [entry["file"] for entry in include] == JARS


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
    loaders = manifest["versions"][minecraft]["loaders"]
    assets = [f"{manifest['mod']['id']}-{version}-mc{minecraft}-{loader}.jar" for loader in loaders]

    values = planned(plan(f"v{version}", assets=assets, manifest=manifest), tmp_path)

    include = json.loads(values["matrix"])["include"]
    assert [entry["loader"] for entry in include] == list(loaders)
    assert [entry["file"] for entry in include] == assets
    # Each copy is named as Gradle names a JAR packaged for that one architecture.
    for entry in include:
        pattern = loaders[entry["loader"]]["packagedArtifact"]["pattern"]
        for file in ("main", "additional"):
            assert entry[f"{file}File"] == pattern.format(
                modVersion=version, minecraftVersion=minecraft, architecture=entry[f"{file}Architecture"]
            )


def text() -> str:
    return WORKFLOW.read_text(encoding="utf-8")


def test_it_runs_when_a_release_is_published_or_from_the_button():
    on = _top_level_block(_lines(WORKFLOW), "on")

    assert [line for line in on if re.match(r"^  \S", line)] == ["  release:", "  workflow_dispatch:"]
    assert "    types: [published]" in on


def test_every_action_is_pinned_by_sha():
    uses = [line for line in _lines(WORKFLOW) if re.match(r"^\s*(?:-\s+)?uses:", line)]
    pinned = {match["action"]: match["sha"] for match in _uses(uses)}

    assert len(uses) == len(_uses(uses)), uses
    assert set(pinned) == {
        "actions/checkout",
        "actions/upload-artifact",
        "actions/download-artifact",
        "itsmeow/curseforge-upload",
    }
    assert pinned["actions/checkout"] == {m["action"]: m["sha"] for m in _uses(_lines(BUILD))}["actions/checkout"]
    release = {m["action"]: m["sha"] for m in _uses(_lines(RELEASE))}
    for action in ("actions/upload-artifact", "actions/download-artifact"):
        assert pinned[action] == release[action]


def test_only_the_job_that_stages_a_draft_can_write():
    lines = _lines(WORKFLOW)
    draft = _job("draft", WORKFLOW)

    # GitHub shows a draft release to nothing less than contents: write.
    assert "permissions: {}" in lines
    assert [line for line in lines if re.match(r"^\s+[\w-]+: write\s*$", line)] == ["      contents: write"]
    assert "      contents: write" in draft
    assert "      contents: read" in _job("plan", WORKFLOW)
    assert "      contents: read" in _job("upload", WORKFLOW)
    # An action can be handed the job's token without the workflow naming it, as checkout is by default. So the
    # job that can write runs no checkout and no action from outside GitHub, and reads no secret.
    assert [match["action"] for match in _uses(draft)] == ["actions/upload-artifact"]
    assert [line for line in draft if "secrets." in line] == []
    assert text().count("persist-credentials: false") == text().count("actions/checkout@") == 2


def test_a_draft_is_uploaded_only_held_unreleased():
    # Only a run that holds the files starts the job that can see a draft, and the plan accepts a draft only
    # from what that job staged.
    assert "    if: github.repository == 'NVIDIAGameWorks/rtx-remix-minecraft' && inputs.hold" in _job(
        "draft", WORKFLOW
    )
    assert "          -AllowDraft:($env:STAGED -eq 'true')" in _job("plan", WORKFLOW)
    # Both of a loader's files are held, the additional one included.
    assert _job("upload", WORKFLOW).count("          manual_release: ${{ inputs.hold || false }}") == 2


def test_only_the_upload_job_reads_the_token():
    upload = _job("upload", WORKFLOW)
    secrets = [line for line in _lines(WORKFLOW) if "secrets." in line]

    # One step asks CurseForge for its game versions and two upload a file each; the token reaches a script only
    # through env.
    assert secrets == [
        "          CURSEFORGE_API_TOKEN: ${{ secrets.CURSEFORGE_API_TOKEN }}",
        "          token: ${{ secrets.CURSEFORGE_API_TOKEN }}",
        "          token: ${{ secrets.CURSEFORGE_API_TOKEN }}",
    ]
    assert [line for line in secrets if line not in upload] == []
    # The organization has no deployment environments, so a job that named one could not start.
    assert [line for line in _lines(WORKFLOW) if re.match(r"^\s+environment:", line)] == []
    assert "cache" not in text().lower()


def test_the_action_is_given_ids_and_never_resolves_a_name_itself():
    upload = _job("upload", WORKFLOW)
    resolver = next(i for i, line in enumerate(upload) if "resolve-curseforge-versions.ps1" in line)
    action = next(i for i, line in enumerate(upload) if "itsmeow/curseforge-upload@" in line)

    # The action drops a name it cannot match and uploads without it, so it only ever sees resolved ids.
    assert resolver < action
    assert "          game_versions: ${{ steps.versions.outputs.ids }}" in upload[action:]
    assert [line for line in upload[action:] if "matrix.gameVersions" in line] == []


def test_no_run_script_expands_an_expression():
    bodies = _run_bodies(_lines(WORKFLOW))

    assert len(bodies) >= 4, bodies
    assert [body for body in bodies if "${{" in body] == []


def test_a_fork_never_uploads():
    upload = _job("upload", WORKFLOW)
    guard = "    if: github.repository == 'NVIDIAGameWorks/rtx-remix-minecraft' && "

    for name in ("draft", "plan"):
        assert [line for line in _job(name, WORKFLOW) if line.startswith(guard)], name
    # The upload starts only after a plan, even though a skipped draft job would otherwise skip it.
    assert "    needs: plan" in upload
    assert "    if: ${{ !cancelled() && needs.plan.result == 'success' }}" in upload


def upload_steps() -> list[list[str]]:
    """The lines of each step of the upload job, in order."""
    upload = _job("upload", WORKFLOW)
    starts = [i for i, line in enumerate(upload) if re.match(r"^      - ", line)]
    return [upload[start:end] for start, end in zip(starts, [*starts[1:], len(upload)], strict=True)]


def is_upload(step: list[str]) -> bool:
    return any("itsmeow/curseforge-upload@" in line for line in step)


def uploads() -> list[list[str]]:
    """The lines of each step of the upload job that hands a file to CurseForge, in order."""
    return [step for step in upload_steps() if is_upload(step)]


def test_the_jar_is_cleaned_split_and_checked_before_anything_is_uploaded():
    upload = _job("upload", WORKFLOW)
    download = next(i for i, line in enumerate(upload) if '"$ASSET_URL" > "upload/$JAR"' in line)
    remove = next(i for i, line in enumerate(upload) if "crashpad_handler" in line and "grep" in line)
    split_step = next(i for i, line in enumerate(upload) if "zip -q -d" in line and "remix-sdk-$" in line)
    check = next(i for i, line in enumerate(upload) if "exe|bat" in line)
    action = next(i for i, line in enumerate(upload) if "itsmeow/curseforge-upload@" in line)

    # Both copies are checked before the first upload, so a copy that fails a check never leaves a loader with one
    # of its two files.
    assert download < remove < split_step < check < action
    assert "exit 1" in [line.strip() for line in upload[check:action]]


def test_each_copy_loses_the_other_architectures_runtime():
    bodies = "\n".join(_run_bodies(_job("upload", WORKFLOW)))

    assert 'zip -q -d "upload/$MAIN_JAR" "native/remix-sdk-$ADDITIONAL_ARCHITECTURE/*"' in bodies
    assert 'zip -q -d "upload/$ADDITIONAL_JAR" "native/remix-sdk-$MAIN_ARCHITECTURE/*"' in bodies


def test_each_copy_is_checked_for_its_own_runtime_before_anything_is_uploaded():
    steps = upload_steps()
    before = "\n".join(_run_bodies([line for step in steps[: steps.index(uploads()[0])] for line in step]))

    for library in ("d3d9.dll", "remixbridge.dll"):
        assert f'grep -qxF "native/remix-sdk-$architecture/{library}"' in before
    assert 'check "$MAIN_JAR" "$MAIN_ARCHITECTURE"' in before
    assert 'check "$ADDITIONAL_JAR" "$ADDITIONAL_ARCHITECTURE"' in before


def test_a_copy_larger_than_curseforge_has_accepted_stops_before_anything_is_uploaded():
    upload = _job("upload", WORKFLOW)
    limit = next(m[1] for line in _lines(WORKFLOW) if (m := re.fullmatch(r'  CURSEFORGE_MAX_BYTES: "(\d+)"', line)))
    size = next(i for i, line in enumerate(upload) if "$CURSEFORGE_MAX_BYTES" in line)
    action = next(i for i, line in enumerate(upload) if "itsmeow/curseforge-upload@" in line)

    # CurseForge does not publish its limit. It has taken 624,308,171 bytes and refused 947 MB.
    assert 624_308_171 <= int(limit) < 947_000_000
    assert size < action


def test_the_x64_copy_is_the_main_file_and_the_arm64_copy_goes_under_it():
    main, additional = uploads()

    assert "        id: main" in main
    assert "          file_path: upload/${{ matrix.mainFile }}" in main
    assert "          display_name: ${{ matrix.mainDisplayName }}" in main
    assert "          relations: ${{ matrix.relations }}" in main
    assert [line for line in main if "parent_file_id" in line] == []

    assert "          parent_file_id: ${{ steps.main.outputs.id }}" in additional
    assert "          file_path: upload/${{ matrix.additionalFile }}" in additional
    assert "          display_name: ${{ matrix.additionalDisplayName }}" in additional
    # CurseForge takes game versions only for a main file; an additional file is filed under its parent's.
    assert [line for line in additional if re.match(r"^\s+(game_versions|relations):", line)] == []
    for step in (main, additional):
        assert "          release_type: ${{ needs.plan.outputs.releaseType }}" in step
        assert "          changelog: ${{ needs.plan.outputs.changelog }}" in step
        assert "          project_id: ${{ env.CURSEFORGE_PROJECT_ID }}" in step


def test_the_additional_file_is_never_uploaded_without_a_parent():
    steps = upload_steps()
    first, second = (i for i, step in enumerate(steps) if is_upload(step))

    # The action uploads a file of its own when its parent is empty, so the id is checked between the two uploads.
    assert second == first + 2
    guard = steps[first + 1]
    assert "          MAIN_FILE_ID: ${{ steps.main.outputs.id }}" in guard
    assert [line for line in guard if re.match(r"^\s+(if|continue-on-error):", line)] == []
    (body,) = _run_bodies(guard)
    missing, recorded = body.split("\n          fi\n")
    assert missing.strip().startswith('if [ -z "$MAIN_FILE_ID" ]; then')
    assert missing.endswith("exit 1")
    # A loader that stops after this is re-run by hand, which starts with removing this file from CurseForge.
    assert "$MAIN_FILE_ID" in recorded
    assert recorded.strip().endswith('>> "$GITHUB_STEP_SUMMARY"')
