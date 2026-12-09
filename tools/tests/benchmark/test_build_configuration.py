# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

import json
import re
import subprocess
import unittest
import xml.etree.ElementTree as ElementTree

from rtx_tools import install, loader_registry
from rtx_tools.benchmark import util

REPO_ROOT = util.PROJECT_DIR
PROJECT_STATE = loader_registry.load_registry()
RUNTIME_POLICY = REPO_ROOT / "packaging" / "runtime-payload.gradle"
FABRIC_BUILD = REPO_ROOT / PROJECT_STATE.get("fabric").module / "build.gradle"
FORGE_BUILD = REPO_ROOT / PROJECT_STATE.get("forge").module / "build.gradle"
LOADER_BUILD = REPO_ROOT / "gradle" / "loader-module.gradle"


class BuildConfigurationTests(unittest.TestCase):
    def test_packaged_artifacts_have_curseforge_friendly_matrix_names(self):
        self.assertEqual(PROJECT_STATE.architectures, ("win64", "arm64"))
        for loader in PROJECT_STATE.loaders:
            self.assertEqual(
                loader.packaged_jar_pattern,
                f"rtx-remix-renderer-{{modVersion}}-mc{{minecraftVersion}}-{loader.id}-{{architecture}}.jar",
            )

    def test_build_tool_versions_are_reproducible(self):
        wrapper = (REPO_ROOT / "gradle" / "wrapper" / "gradle-wrapper.properties").read_text(encoding="utf-8")

        for loader in PROJECT_STATE.loaders:
            self.assertNotIn("SNAPSHOT", loader.gradle_plugin_version.upper())

        checksum = re.search(r"(?m)^distributionSha256Sum=([0-9a-f]{64})$", wrapper)
        self.assertIsNotNone(checksum)

    def test_loader_installer_hashes_are_pinned(self):
        installer = (REPO_ROOT / "packaging" / "installer.ps1").read_text(encoding="utf-8")
        for name in ("FORGE_INSTALLER_SHA256", "NEOFORGE_INSTALLER_SHA256"):
            with self.subTest(name=name):
                self.assertRegex(
                    installer,
                    rf"(?m)^\$script:{name}\s*=\s*'[0-9a-f]{{64}}'$",
                )

    def test_packaging_uses_an_explicit_distributable_archive_task(self):
        build = LOADER_BUILD.read_text(encoding="utf-8")

        self.assertNotIn("startParameter.taskNames", build)
        self.assertIn('tasks.register("packageJar${taskSuffix}", Zip)', build)
        self.assertIn("tasks.register('packageJar')", build)
        self.assertIn("tasks.register('verifyPackageJar')", build)
        self.assertIn("destinationDirectory.set(layout.buildDirectory.dir('distributions'))", build)

    def test_release_runtime_payload_excludes_every_pdb(self):
        policy = RUNTIME_POLICY.read_text(encoding="utf-8")

        self.assertIn("name.toLowerCase(java.util.Locale.ROOT).endsWith('.pdb')", policy)
        self.assertIn("it.toLowerCase(java.util.Locale.ROOT).endsWith('.pdb')", policy)
        self.assertIn("Distributable JAR contains a PDB symbol file", policy)
        self.assertIn("name == '.local-sdk-source'", policy)
        self.assertIn("Distributable JAR contains a local SDK source marker", policy)
        self.assertIn("include 'remixbridge.dll'", policy)
        self.assertNotIn("include 'remixbridge.dll', 'remixbridge.pdb'", policy)
        self.assertNotIn('required.add("native/remix-sdk-${arch}/remixbridge.pdb")', policy)

    def test_installer_runtime_verifier_covers_the_shared_payload(self):
        policy = RUNTIME_POLICY.read_text(encoding="utf-8")

        self.assertIn("ext.checkRuntimeSourceHomogeneity", policy)
        self.assertIn("ext.verifyRuntimePayloadDirectory", policy)
        for required in (
            "native/remix-sdk-${arch}/d3d9.dll",
            "native/remix-sdk-${arch}/remixbridge.dll",
            "native/rtx.conf",
            "native/textures/${it}",
            "packaging/licenses/",
        ):
            self.assertIn(required, policy)
        self.assertIn("Installer runtime contains a PDB symbol file", policy)
        self.assertIn("Installer runtime contains a local SDK source marker", policy)
        self.assertIn("Installer runtime must not contain a Python runtime", policy)

    def test_release_staging_uses_verified_loader_specific_package_archives(self):
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")
        staging = re.search(
            r"(?ms)^def stageReleaseArchiveTask = tasks.register\('stageReleaseArchive', Sync\) \{(.+?)^\}", build
        )
        self.assertIsNotNone(staging, "release staging must remove stale files through Sync")
        assert staging is not None
        body = staging.group(1)
        self.assertIn('dependsOn declaredLoaders.collect { "${it.projectPath}:verifyInstallerThinJar" }', body)
        self.assertIn("into layout.buildDirectory.dir('release')", body)
        self.assertIn("declaredLoaders.each { loader ->", body)
        self.assertIn("from(installerThinArchives[loader.id])", body)
        self.assertIn('into "components/${loader.id}"', body)
        self.assertIn("with runtimePayloadSpec(projectDir, supportedRuntimeArches)", body)
        self.assertIn("into('runtime')", body)
        self.assertIn("withPropertyName('runtimeSourceMarkers')", body)
        self.assertIn("checkRuntimeSourceHomogeneity(projectDir, supportedRuntimeArches)", body)
        self.assertIn("verifyRuntimePayloadDirectory(", body)
        self.assertIn("layout.buildDirectory.dir('release/runtime')", body)
        for name in ("install.bat", "installer.ps1", "migrate_resource_packs.ps1", "INSTALLER_REFERENCE.md"):
            self.assertIn(f"'packaging/{name}'", body)
        self.assertIn("from('packaging/INSTALL.md')", body)
        self.assertIn("rename { 'README.md' }", body)
        self.assertIn("from 'LICENSE', 'NOTICE', 'THIRD_PARTY_NOTICES.md'", body)
        self.assertIn("from('packaging/licenses')", body)
        self.assertIn("into 'packaging/licenses'", body)
        # The only resource pack is the zipped Materials pack; the retired baseline pack must not come back.
        self.assertRegex(body, r"from\(materialsArchiveTask\) \{\s*into 'resourcepacks'\s*\}")
        self.assertEqual(body.count("resourcepacks"), 1)
        self.assertNotIn("LabPBR", body)
        self.assertNotIn("*.jar", body)
        # The showcase world rides beside it, where a launcher's saves folder expects it. Both zips stay whole:
        # the installer decides at install time which of them to unpack.
        self.assertRegex(body, r"from\(worldArchiveTask\) \{\s*into 'saves'\s*\}")
        self.assertEqual(body.count("saves"), 1)

    def test_release_content_pins_come_from_tools_config(self):
        # The installer offers the pack and world the release carries; development launches stage the ones
        # tools/config.json pins. Players and developers must see the same content, so there is one pin file.
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")
        self.assertIn("new groovy.json.JsonSlurper().parse(releaseContentConfigFile)", build)
        self.assertIn("def releaseContentConfigFile = file('tools/config.json')", build)
        for key in ("resourcePack.package", "resourcePack.version", "world.name", "world.version"):
            self.assertIn(f"releaseContentConfig.{key}", build)
        self.assertFalse((REPO_ROOT / "packman" / "art-pack.packman.xml").exists())
        self.assertNotIn("art-pack.packman.xml", build)

    def test_release_content_pins_match_the_names_the_installer_looks_for(self):
        # A pin the installer's file name patterns do not match would build a zip the installer silently ignores,
        # so fetchReleaseContent refuses it. The pins in the repository must pass that check.
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")
        materials = re.search(r"materialsVersion ==~ /([^/]+)/", build)
        world = re.search(r"worldVersion ==~ /([^/]+)/", build)
        assert materials is not None and world is not None
        tools_config = json.loads((REPO_ROOT / "tools" / "config.json").read_text(encoding="utf-8"))
        self.assertRegex(tools_config["resourcePack"]["version"], f"^(?:{materials.group(1)})$")
        self.assertRegex(tools_config["world"]["version"], f"^(?:{world.group(1)})$")

    def test_release_content_zips_are_reproducible_and_named_for_the_installer(self):
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")
        for task, name in (
            ("materialsArchive", "RTX-Remix-Materials-${materialsVersion}.zip"),
            ("worldArchive", "RTX-Remix-Showcase-World-${worldVersion}.zip"),
        ):
            with self.subTest(task=task):
                archive = re.search(rf"(?ms)^def {task}Task = tasks.register\('{task}', Zip\) \{{(.+?)^\}}", build)
                self.assertIsNotNone(archive, f"{task} must be a Zip task")
                assert archive is not None
                body = archive.group(1)
                # installer.ps1 finds each zip by this name, in the bundle and in the game folder.
                self.assertIn(f'archiveFileName.set("{name}")', body)
                self.assertIn("destinationDirectory.set(layout.buildDirectory.dir('release-content'))", body)
                self.assertIn("dependsOn fetchReleaseContentTask", body)
                self.assertIn("duplicatesStrategy = DuplicatesStrategy.FAIL", body)
                self.assertIn("preserveFileTimestamps = false", body)
                self.assertIn("reproducibleFileOrder = true", body)

    def test_the_installer_looks_for_the_materials_zip_the_build_names(self):
        # installer.ps1 installs, replaces, and removes only resource packs with this name, so it must be
        # materialsArchive's RTX-Remix-Materials-${materialsVersion}.zip for every version fetchReleaseContent accepts.
        installer = (REPO_ROOT / "packaging" / "installer.ps1").read_text(encoding="utf-8")
        self.assertIn(r"$script:ART_PACK_PATTERN = '^RTX-Remix-Materials-\d+\.\d+\.\d+\.zip$'", installer.splitlines())
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")
        materials = re.search(r"materialsVersion ==~ /([^/]+)/", build)
        assert materials is not None
        self.assertEqual(materials.group(1), r"\d+\.\d+\.\d+")

    def test_the_installer_looks_for_the_world_zip_the_build_names(self):
        # installer.ps1 unpacks only a world zip with this name, so it must match worldArchive's
        # RTX-Remix-Showcase-World-${worldVersion}.zip for every version fetchReleaseContent accepts, v or no v.
        installer = (REPO_ROOT / "packaging" / "installer.ps1").read_text(encoding="utf-8").splitlines()
        self.assertIn(r"$script:WORLD_ZIP_PATTERN = '^RTX-Remix-Showcase-World-v?\d+\.\d+\.\d+\.zip$'", installer)
        # It installs the save from the folder worldArchive puts it in, under the same name.
        self.assertIn("$script:WORLD_FOLDER_NAME = 'NVIDIA RTX Demo'", installer)
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")
        world = re.search(r"worldVersion ==~ /([^/]+)/", build)
        assert world is not None
        self.assertEqual(world.group(1), r"v?\d+\.\d+\.\d+")

    def test_materials_zip_is_a_pack_minecraft_lists(self):
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")
        archive = re.search(
            r"(?ms)^def materialsArchiveTask = tasks.register\('materialsArchive', Zip\) \{(.+?)^\}", build
        )
        assert archive is not None
        body = archive.group(1)
        self.assertIn("exclude '.packman*'", body)
        # The pack's own pack.mcmeta is replaced by the one materialsPackMeta writes.
        self.assertIn("exclude 'pack.mcmeta'", body)
        self.assertIn("from(materialsPackMetaTask)", body)
        # The pack's own icon ships; its README and license give way to the release's.
        self.assertNotIn("pack.png", body)
        self.assertIn("exclude 'README.txt'", body)
        self.assertIn("exclude 'LICENSE.txt'", body)
        self.assertIn("from('packaging/content/materials/README.txt')", body)
        self.assertIn("filter(ReplaceTokens, tokens: [VERSION: materialsVersion])", body)
        self.assertIn("from('packaging/content/LICENSE-CC-BY-4.0.txt')", body)
        self.assertIn("rename { 'LICENSE.txt' }", body)
        meta = re.search(r"(?ms)^def materialsPackMetaTask = tasks.register\('materialsPackMeta'\) \{(.+?)^\}", build)
        assert meta is not None
        # Minecraft shows the description in its pack list; pack_format stays as the pack's authors set it.
        self.assertIn("def materialsDescription = 'LabPBR textures by NVIDIA for RTX Remix'", build)
        self.assertIn("meta.pack.description = materialsDescription", meta.group(1))
        self.assertNotIn("pack_format", meta.group(1))

    def test_world_zip_keeps_only_the_world_a_player_needs(self):
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")
        archive = re.search(r"(?ms)^def worldArchiveTask = tasks.register\('worldArchive', Zip\) \{(.+?)^\}", build)
        self.assertIsNotNone(archive)
        assert archive is not None
        body = archive.group(1)
        world = re.search(r'(?ms)from\("\$\{worldDir\}/world"\) \{(.+?)^    \}', body)
        self.assertIsNotNone(world, "the world must come from the Packman package's world/ folder")
        assert world is not None
        included = re.search(r"include (.+)", world.group(1))
        assert included is not None
        patterns = re.findall(r"'([^']+)'", included.group(1))
        # No session.lock, playerdata, advancements, stats, datapacks, level.dat_old or Paper's files: a launcher
        # opens the world fresh, as a player's first visit would.
        self.assertEqual(len(patterns), 8)
        self.assertEqual(
            set(patterns),
            {"DIM-1/**", "DIM1/**", "data/**", "entities/**", "poi/**", "region/**", "icon.png", "level.dat"},
        )
        self.assertIn("into 'NVIDIA RTX Demo'", world.group(1))
        # The README and license sit beside level.dat in the world folder, not at the zip's root.
        for source in ("packaging/content/world/README.txt", "packaging/content/LICENSE-CC-BY-4.0.txt"):
            beside = re.search(rf"(?ms)from\('{re.escape(source)}'\) \{{(.+?)^    \}}", body)
            self.assertIsNotNone(beside, source)
            assert beside is not None
            self.assertIn("into 'NVIDIA RTX Demo'", beside.group(1))
        self.assertIn("filter(ReplaceTokens, tokens: [VERSION: worldVersion])", body)
        self.assertIn("rename { 'LICENSE.txt' }", body)

    def test_release_content_links_live_under_remix_runtime(self):
        # A checkout of a commit that tracks files under a Packman junction writes and deletes them in the shared
        # package cache, so the pack's and world's links stay where git has never tracked a file.
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")
        self.assertIn("def artPackDir = 'remix-runtime/art-pack'", build)
        self.assertIn("def worldDir = 'remix-runtime/world'", build)
        fetch = re.search(
            r"(?ms)^def fetchReleaseContentTask = tasks.register\('fetchReleaseContent'\) \{(.+?)^\}", build
        )
        self.assertIsNotNone(fetch)
        assert fetch is not None
        body = fetch.group(1)
        # The generated manifest links each dependency at one of those two paths and nowhere else.
        self.assertEqual(re.findall(r"link: (\w+)", body), ["artPackDir", "worldDir"])
        self.assertIn("linkPath: file(pin.link).absolutePath.replace('\\\\', '/')", body)
        self.assertIn("pkg: releaseContentConfig.resourcePack.package", body)
        self.assertIn('pkg: "rtx_remix_minecraft_world_${releaseContentConfig.world.name}"', body)
        self.assertIn("'pull', temporaryManifest.absolutePath", body)
        self.assertIn("inputs.file(releaseContentConfigFile)", body)
        self.assertIn("/remix-runtime/", (REPO_ROOT / ".gitignore").read_text(encoding="utf-8").splitlines())

    def test_release_content_runs_packman_by_a_relative_path(self):
        # cmd /c strips the outer quotes of a quoted script path, which splits a checkout path containing spaces, so
        # the pull runs packman.cmd from its own folder, as fetchRuntimeTextures does.
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")
        fetch = re.search(
            r"(?ms)^def fetchReleaseContentTask = tasks.register\('fetchReleaseContent'\) \{(.+?)^\}", build
        )
        assert fetch is not None
        body = fetch.group(1)
        self.assertIn("workingDir packmanDirectory", body)
        self.assertIn("commandLine 'cmd', '/d', '/c', '.\\\\packman.cmd', 'pull', temporaryManifest.absolutePath", body)
        self.assertNotIn("'packman.cmd').absolutePath", body)

    def test_root_lifecycle_tasks_aggregate_both_modules_without_nested_wrappers(self):
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")
        settings = (REPO_ROOT / "settings.gradle").read_text(encoding="utf-8")
        self.assertIn("state.loaders.each", settings)
        for task in ("build", "test", "package"):
            aggregate = re.search(rf"(?ms)^tasks\.register\('{task}'\) \{{(.+?)^\}}", build)
            self.assertIsNotNone(aggregate)
            assert aggregate is not None
            self.assertIn(f'dependsOn declaredLoaders.collect {{ "${{it.projectPath}}:{task}" }}', aggregate.group(1))
        clean = re.search(r"(?ms)^tasks\.register\('clean', Delete\) \{(.+?)^\}", build)
        self.assertIsNotNone(clean)
        assert clean is not None
        self.assertIn('dependsOn declaredLoaders.collect { "${it.projectPath}:clean" }', clean.group(1))
        for nested_build_file in (
            "forge/gradlew",
            "forge/gradlew.bat",
            "forge/settings.gradle",
            "forge/gradle.properties",
            "forge/gradle/wrapper/gradle-wrapper.jar",
            "forge/gradle/wrapper/gradle-wrapper.properties",
        ):
            with self.subTest(nested_build_file=nested_build_file):
                self.assertFalse((REPO_ROOT / nested_build_file).exists())
        self.assertNotIn("gradlew", build)

    def test_loader_modules_use_symmetric_conventional_layouts(self):
        for loader in PROJECT_STATE.loaders:
            with self.subTest(loader=loader.id):
                module = REPO_ROOT / loader.module
                self.assertTrue((module / "src/main/java").is_dir())
                self.assertTrue((module / "src/main/resources").is_dir())
                self.assertTrue((module / "src/test/java").is_dir())
                self.assertFalse((module / "main").exists())
                self.assertFalse((module / "test").exists())

    def test_forge_build_refreshes_the_runnable_jarjar_artifact(self):
        build = FORGE_BUILD.read_text(encoding="utf-8")
        lifecycle = re.search(r"(?ms)^tasks\.named\('build'\) \{(.+?)^\}", build)
        self.assertIsNotNone(lifecycle)
        assert lifecycle is not None
        self.assertIn("dependsOn 'jarJar'", lifecycle.group(1))
        jarjar = re.search(r"(?ms)^tasks\.named\('jarJar'\) \{(.+?)^\}", build)
        self.assertIsNotNone(jarjar)
        assert jarjar is not None
        for name in ("LICENSE", "NOTICE", "THIRD_PARTY_NOTICES.md"):
            self.assertIn(f"rootProject.file('{name}')", jarjar.group(1))
            self.assertIn(f"'META-INF/{name}'", build)

    def test_run_client_migrates_development_resource_packs(self):
        convention = LOADER_BUILD.read_text(encoding="utf-8")
        self.assertIn("tasks.register('migrateDevelopmentResourcePacks', Exec)", convention)
        self.assertIn("packaging/migrate_resource_packs.ps1", convention)
        self.assertIn("rootProject.file('run').absolutePath", convention)
        self.assertIn("'-MinecraftVersion', minecraftVersion", convention)
        self.assertIn("'-ModLoader', loader.displayName", convention)
        self.assertIn("tasks.matching { it.name == 'runClient' }.configureEach", convention)
        self.assertIn("dependsOn migrateDevelopmentResourcePacksTask", convention)

    def test_compilation_prepares_the_runtime_for_authenticated_launches(self):
        convention = LOADER_BUILD.read_text(encoding="utf-8")
        classes = re.search(r"(?ms)^tasks\.named\('classes'\) \{(.+?)^\}", convention)
        self.assertIsNotNone(classes)
        assert classes is not None
        self.assertIn("dependsOn ':setupRuntime'", classes.group(1))

    def test_distributable_jar_carries_the_runtime_textures(self):
        # A launcher such as CurseForge installs the JAR alone, with no installer to copy textures beside it, so the
        # JAR must carry every runtime texture for NativeExtractor to write into the game directory.
        build = LOADER_BUILD.read_text(encoding="utf-8")
        policy = RUNTIME_POLICY.read_text(encoding="utf-8")
        package = re.search(
            r"(?ms)^def packageJarTasks = packageRuntimeArches.collectEntries \{ variant, runtimeArches ->(.+?)^\}",
            build,
        )
        verify = re.search(r"(?ms)^def verifyPackageJarTasks = packageJarArchives.collectEntries \{(.+?)^\}", build)
        assert package is not None and verify is not None
        self.assertIn("dependsOn ':fetchRuntimeTextures'", package.group(1))
        self.assertIn("with runtimePayloadSpec(repoRoot, runtimeArches)", package.group(1))
        self.assertIn("verifyRuntimePayloadArchive(", verify.group(1))
        self.assertRegex(policy, r"from\(new File\(repoRoot, 'remix-runtime/textures'\)\) \{")
        self.assertIn("into 'native/textures'", policy)
        self.assertIn("include runtimeTextureFiles", policy)
        self.assertIn('required.add("native/textures/${it}")', policy)
        self.assertNotIn("must not contain packaging textures", build)

    def test_default_distributable_is_universal_but_arch_can_be_narrowed(self):
        build = LOADER_BUILD.read_text(encoding="utf-8")
        policy = RUNTIME_POLICY.read_text(encoding="utf-8")
        declaration = re.search(r"(?ms)^def packageRuntimeArches = (.+?)^def packageJarTasks", build)
        self.assertIsNotNone(declaration)
        assert declaration is not None
        self.assertIn("? [universal: supportedRuntimeArches]", declaration.group(1))
        self.assertIn(": [(archProperty): [archProperty]]", declaration.group(1))
        self.assertIn("checkRuntimeSourceHomogeneity(repoRoot, runtimeArches)", build)
        self.assertIn("resolved.replace('-{architecture}', '')", policy)

    def test_release_archive_zips_the_staged_installable_tree(self):
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")
        archive = re.search(r"(?ms)^def releaseArchiveTask = tasks.register\('releaseArchive', Zip\) \{(.+?)^\}", build)
        self.assertIsNotNone(archive)
        assert archive is not None
        body = archive.group(1)
        self.assertIn("group = 'build'", body)
        self.assertIn("from(stageReleaseArchiveTask)", body)
        self.assertIn("archiveVersion.set(resolvedBuildVersion)", body)
        self.assertIn("destinationDirectory.set(layout.buildDirectory.dir('distributions'))", body)
        self.assertIn("preserveFileTimestamps = false", body)
        self.assertIn("reproducibleFileOrder = true", body)

    def test_release_archive_is_the_installer_bundle(self):
        # The release carries the JAR, the pack and the world as separate files, so the bundle that holds the
        # installer and both zips has to read as the installer, not as a second copy of the mod.
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")
        archive = re.search(r"(?ms)^def releaseArchiveTask = tasks.register\('releaseArchive', Zip\) \{(.+?)^\}", build)
        assert archive is not None
        body = archive.group(1)
        self.assertIn("archiveClassifier.set('installer')", body)
        # The installer's name stays apart from both loader JARs, which have no classifier.
        jar = re.search(
            r"(?ms)^def packageJarTasks = packageRuntimeArches.collectEntries \{ variant, runtimeArches ->(.+?)^\}",
            LOADER_BUILD.read_text(encoding="utf-8"),
        )
        assert jar is not None
        self.assertNotIn("archiveClassifier", jar.group(1))

    def test_release_assets_include_every_loader_universal_jar(self):
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")
        assets = re.search(
            r"(?ms)^def stageReleaseAssetsTask = tasks.register\('stageReleaseAssets', Sync\) \{(.+?)^\}",
            build,
        )
        self.assertIsNotNone(assets, "release assets must be staged through Sync so a stale file cannot be uploaded")
        assert assets is not None
        body = assets.group(1)
        self.assertIn("dependsOn declaredLoaders.collect { it.gradle['package'] }", body)
        self.assertIn("into layout.buildDirectory.dir('release-assets')", body)
        self.assertIn("duplicatesStrategy = DuplicatesStrategy.FAIL", body)
        # Every declared loader's universal JAR, both content zips, and the bundle, and nothing else.
        self.assertIn("packageVariants.each { variant ->", body)
        self.assertIn("from(loaderArchives[loader.id][variant])", body)
        self.assertIn("from(materialsArchiveTask)", body)
        self.assertIn("from(worldArchiveTask)", body)
        self.assertIn("from(releaseArchiveTask)", body)
        self.assertNotIn("include", body)
        self.assertNotIn("exclude", body)

    def test_ordinary_builds_do_not_fetch_release_content(self):
        # The world is hundreds of megabytes, so build, test and package must never pull it. Only release staging
        # may name the content tasks. The tools suite does not run Gradle and the tooling job does not set up Java, so
        # this reads build.gradle instead of running `gradlew build --dry-run`.
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")
        content = ("fetchReleaseContent", "materialsPackMeta", "materialsArchive", "worldArchive")
        release = ("stageReleaseArchive", "releaseArchive", "stageReleaseAssets")
        remaining = re.sub(r"(?ms)^gradle\.taskGraph\.whenReady \{ graph ->\n.+?^\}\n", "", build)
        # Cut each task's definition out of the script. What is left is every other task, and none may name them.
        for name in (*content, *release):
            definition = rf"(?ms)^(?:def \w+ = )?tasks\.register\('{name}'[^\n]*\{{\n.+?^\}}\n"
            self.assertEqual(len(re.findall(definition, remaining)), 1, f"{name} must be defined exactly once")
            remaining = re.sub(definition, "", remaining)
        for name in (*content, *release):
            with self.subTest(reference=name):
                # Not assertNotRegex: its failure message would print the whole script.
                reference = re.search(rf".*\b{name}(?:Task)?\b.*", remaining)
                self.assertIsNone(
                    reference,
                    f"{name} may be named only by the release tasks, so no ordinary build reaches it: "
                    f"{reference.group(0).strip() if reference else ''}",
                )

    def test_python_guard_pattern_rejects_python_payloads_only(self):
        # verifyPackageJar's pattern is the whole defence against a runtime pin
        # that brings the interpreter or USD bindings back, so its behaviour is
        # pinned here: the nv-usd layouts that shipped, nested and renamed
        # interpreters, and nothing legitimate. java.util.regex and re agree on
        # every construct the pattern uses.
        policy = RUNTIME_POLICY.read_text(encoding="utf-8")
        declaration = re.search(r"(?m)^\s*def pythonEntry = ~/(.+)/\s*$", policy)
        if declaration is None:
            self.fail("verifyPackageJar's pythonEntry pattern is missing")
        pattern = re.compile(declaration.group(1))

        rejected = [
            "native/remix-sdk-win64/python310.dll",
            "native/remix-sdk-arm64/python311.dll",
            "native/remix-sdk-win64/usd_python.dll",
            "native/remix-sdk-win64/python/",
            "native/remix-sdk-win64/python/pxr/Ar/_ar.pyd",
            "native/remix-sdk-win64/python/pxr/Ar/__pycache__/__init__.cpython-311.pyc",
            "native/remix-sdk-win64/lib/python310.dll",
            "native/remix-sdk-win64/libpython3.11.dll",
            "native/remix-sdk-win64/python311_d.dll",
            "native/remix-sdk-win64/boost_python310-vc142-mt-x64-1_76.dll",
            "native/remix-sdk-win64/python3.11/os.py",
            "native/remix-sdk-win64/lib/python3.11/site-packages/foo.pyc",
            "native/remix-sdk-win64/PYTHON311.DLL",
        ]
        accepted = [
            "native/remix-sdk-win64/d3d9.dll",
            "native/remix-sdk-win64/usd_usd.dll",
            "native/remix-sdk-win64/tbb12.dll",
            "native/remix-sdk-win64/usd/plugins/RemixParticleSystem.dll",
            "native/remix-sdk-win64/usd/usd/resources/codegenTemplates/__init__.py",
            "native/remix-sdk-win64/usd/usd/resources/plugInfo.json",
            "native/rtx.conf",
            "python311.dll",
        ]
        for name in rejected:
            with self.subTest(name=name):
                self.assertIsNotNone(pattern.fullmatch(name), "the Python guard must reject this entry")
        for name in accepted:
            with self.subTest(name=name):
                self.assertIsNone(pattern.fullmatch(name), "the Python guard must accept this entry")

    def test_runtime_textures_link_on_a_path_git_has_never_tracked(self):
        # A checkout of a commit that tracks files under a Packman junction writes and deletes them in the shared
        # package cache, as packaging/textures/ did for every commit before the textures moved to Packman.
        manifest = ElementTree.parse(REPO_ROOT / "packman" / "textures.packman.xml")
        dependency = manifest.find("dependency")
        assert dependency is not None
        # The path as written, not resolved: where git meets the link matters, not which package it reaches.
        self.assertEqual(dependency.attrib["linkPath"], "../remix-runtime/textures")
        self.assertIn("/remix-runtime/", (REPO_ROOT / ".gitignore").read_text(encoding="utf-8").splitlines())
        history = subprocess.run(
            ["git", "-C", str(REPO_ROOT), "log", "--all", "--format=%h", "-1", "--", "remix-runtime"],
            capture_output=True,
            text=True,
            check=True,
        )
        self.assertEqual(history.stdout.strip(), "", "remix-runtime/ must never hold tracked files")
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")
        self.assertIn("def runtimeTexturesDir = 'remix-runtime/textures'", build)
        self.assertNotRegex(build, r"from\(?\s*'packaging/textures'")

    def test_runtime_texture_check_names_the_files_the_mod_and_installer_load(self):
        policy = RUNTIME_POLICY.read_text(encoding="utf-8")
        listed = re.search(r"(?ms)^ext\.runtimeTextureFiles = \[([^\]]*)\]", policy)
        self.assertIsNotNone(listed, "the shared runtime policy must list the textures it verifies")
        assert listed is not None
        checked = set(re.findall(r"'([^']+)'", listed.group(1)))
        loaded = set()
        minecraft_module = json.loads((REPO_ROOT / "project-state.json").read_text(encoding="utf-8"))["versions"][
            PROJECT_STATE.minecraft_version
        ]["minecraft"]["module"]
        for source in (REPO_ROOT / minecraft_module / "main" / "java").rglob("*.java"):
            loaded.update(re.findall(r'"textures/([^"/]+\.dds)"', source.read_text(encoding="utf-8")))
        installer = (REPO_ROOT / "packaging" / "installer.ps1").read_text(encoding="utf-8")
        installer_paths = set(re.findall(r"'textures\\([^'\\]+\.dds)'", installer))
        obsolete = set(install.OBSOLETE_RUNTIME_TEXTURE_FILES)
        self.assertTrue(checked)
        self.assertEqual(checked, loaded)
        self.assertEqual(checked, set(install.RUNTIME_TEXTURE_FILES))
        self.assertTrue(checked.isdisjoint(obsolete))
        self.assertEqual(checked | obsolete, installer_paths)

    def test_runtime_staging_uses_incremental_copy_tasks(self):
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")

        self.assertIn("tasks.register('syncRuntimeSdk', Sync)", build)
        self.assertIn("tasks.register('syncRuntimeTextures', Sync)", build)
        self.assertIn("include runtimeTextureFiles", build)
        self.assertNotIn("tasks.register('syncDevelopmentResourcePack', Sync)", build)

    def test_runtime_config_copy_declares_only_its_own_output(self):
        # A Copy into 'run' declares the whole run directory as its output, so Gradle
        # fingerprints every file under it and fails on any file a still-running
        # client holds open. The task must own exactly run/rtx.conf.
        build = (REPO_ROOT / "build.gradle").read_text(encoding="utf-8")

        self.assertNotIn("tasks.register('copyRuntimeConfig', Copy)", build)
        self.assertIn("tasks.register('copyRuntimeConfig')", build)
        self.assertIn("outputs.file(target)", build)
        self.assertIn("file('run/rtx.conf')", build)

    def test_dev_instance_fabric_api_comes_from_the_pinned_dependency(self):
        build = FABRIC_BUILD.read_text(encoding="utf-8")
        task = re.search(r"(?ms)^tasks.register\('stageFabricApi', Copy\) \{(.+?)^\}", build)
        self.assertIsNotNone(task)
        assert task is not None
        self.assertIn("into layout.buildDirectory.dir('dev')", task.group(1))
        self.assertIn("rename { 'fabric-api.jar' }", task.group(1))
        self.assertNotIn("The benchmark CLI passes", build)


if __name__ == "__main__":
    unittest.main()
