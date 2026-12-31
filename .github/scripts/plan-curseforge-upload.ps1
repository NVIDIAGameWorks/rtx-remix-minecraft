# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

# Decides what the curseforge workflow uploads for one release: for each
# loader the released commit's project-state.json declares, the release JAR to
# fetch and the two files the workflow makes from it, with the names, game
# versions, dependency, and changelog CurseForge shows for them. It reads
# the release as `gh release view --json isDraft,isPrerelease,body,assets`
# wrote it and uploads nothing itself. Each upload carries the API URL of the
# asset it was planned from, so the upload fetches that asset and no other. A
# draft is planned only with -AllowDraft, which the workflow passes when the
# draft was staged for a run that holds the files unreleased. Runs under
# Windows PowerShell 5.1 and PowerShell 7.

[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Tag,
    [Parameter(Mandatory)][string]$ReleasePath,
    [Parameter(Mandatory)][string]$ProjectStatePath,
    [string]$Repository,
    [string]$GitHubOutput,
    [switch]$AllowDraft
)

$ErrorActionPreference = 'Stop'

# CurseForge project slugs each loader's file requires. Forge and NeoForge
# need nothing beyond the loader.
$loaderRelations = @{
    fabric = 'fabric-api:requiredDependency'
}

# A release JAR holds the runtime for every architecture, which makes it
# larger than CurseForge takes. Each loader is uploaded as one copy per
# architecture, holding that architecture's runtime alone. CurseForge's app
# installs a project's main files only, so the x64 copy is the main file and
# the ARM64 copy an additional file under it, for a person to download.
$mainArchitecture = 'win64'
$additionalArchitecture = 'arm64'
$architectureNames = @{
    win64 = 'x64'
    arm64 = 'ARM64'
}

function Read-JsonFile {
    param([string]$Path, [string]$Description)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        throw "Missing $Description at '$Path'."
    }
    try {
        return Get-Content -LiteralPath $Path -Raw -Encoding utf8 | ConvertFrom-Json
    } catch {
        throw "$Description is not valid JSON: $($_.Exception.Message)"
    }
}

try {
    # The default target's tag is v<mod-version>; another target's is
    # mc/<minecraft-version>/v<mod-version>, as the release workflow names them.
    $tagMatch = [regex]::Match($Tag, '^(?:mc/(?<minecraft>[^/]+)/)?v(?<mod>[^/]+)$')
    if (-not $tagMatch.Success) {
        throw "Tag '$Tag' is not a release tag. Expected v<mod-version> or mc/<minecraft-version>/v<mod-version>."
    }

    $state = Read-JsonFile $ProjectStatePath 'The released project-state.json'
    $release = Read-JsonFile $ReleasePath 'The release description'
    if ($release.isDraft -and -not $AllowDraft) {
        throw "Release '$Tag' is still a draft. Publish it, or run the workflow by hand with hold ticked to rehearse its upload."
    }

    $modVersion = [string]$state.mod.version
    if ($tagMatch.Groups['mod'].Value -cne $modVersion) {
        throw "Tag '$Tag' names version $($tagMatch.Groups['mod'].Value), but its project-state.json declares $modVersion."
    }
    $minecraftVersion = if ($tagMatch.Groups['minecraft'].Success) {
        $tagMatch.Groups['minecraft'].Value
    } else {
        [string]$state.defaultMinecraftVersion
    }
    $versionProperty = $state.versions.PSObject.Properties[$minecraftVersion]
    if ($null -eq $versionProperty) {
        throw "Tag '$Tag' names Minecraft $minecraftVersion, which its project-state.json does not declare."
    }
    $version = $versionProperty.Value

    # The workflow has one upload step for each of the two files, so a release
    # built for anything else would leave a runtime in no file, or plan a file
    # without one.
    $architectures = @($state.architectures | Where-Object { $null -ne $_ } | ForEach-Object { [string]$_ } | Sort-Object)
    $planned = @($mainArchitecture, $additionalArchitecture | Sort-Object)
    if (($architectures -join ',') -cne ($planned -join ',')) {
        $declared = if ($architectures.Count -gt 0) { $architectures -join ', ' } else { 'none' }
        throw "Tag '$Tag' declares the architectures $declared in its project-state.json, but the upload is planned for exactly $($planned -join ' and ')."
    }

    # CurseForge files Minecraft versions under a type named for the minor
    # release, and other games reuse the same version names, so the type is
    # part of the request: "Minecraft 1.21:1.21.1".
    $minecraftParts = $minecraftVersion.Split('.')
    if ($minecraftParts.Count -lt 2) {
        throw "Minecraft version '$minecraftVersion' has no minor release to name its CurseForge version type."
    }
    $minecraftGameVersion = "Minecraft $($minecraftParts[0]).$($minecraftParts[1]):$minecraftVersion"

    $assets = @($release.assets)
    $uploads = @()
    foreach ($loaderProperty in @($version.loaders.PSObject.Properties |
                Where-Object { $_.MemberType -eq 'NoteProperty' })) {
        $loaderId = $loaderProperty.Name
        $loaderName = [string]$loaderProperty.Value.displayName
        $file = "$($state.mod.id)-$modVersion-mc$minecraftVersion-$loaderId.jar"
        $asset = @($assets | Where-Object { $_.name -ceq $file })
        if ($asset.Count -ne 1) {
            throw "Release '$Tag' has no '$file' for its declared $loaderName loader."
        }
        $assetUrl = [string]$asset[0].apiUrl
        if (-not $assetUrl) {
            throw "Release '$Tag' does not say where to download '$file'."
        }
        $relations = if ($loaderRelations.ContainsKey($loaderId)) { $loaderRelations[$loaderId] } else { '' }
        $title = "$($state.mod.displayName) $modVersion"
        $uploads += [ordered]@{
            loader = $loaderId
            file = $file
            assetUrl = $assetUrl
            gameVersions = "$minecraftGameVersion,$loaderName,Java $($version.minecraft.javaTarget),Client,Server"
            relations = $relations
            mainArchitecture = $mainArchitecture
            mainFile = $file -replace '\.jar$', "-$mainArchitecture.jar"
            mainDisplayName = "$title ($loaderName, $($architectureNames[$mainArchitecture]))"
            additionalArchitecture = $additionalArchitecture
            additionalFile = $file -replace '\.jar$', "-$additionalArchitecture.jar"
            additionalDisplayName = "$title ($loaderName, $($architectureNames[$additionalArchitecture]))"
        }
    }
    if ($uploads.Count -eq 0) {
        throw "Minecraft $minecraftVersion declares no loaders in the released project-state.json."
    }

    $matrix = @{ include = @($uploads) } | ConvertTo-Json -Compress -Depth 5
    $releaseType = if ($release.isPrerelease) { 'beta' } else { 'release' }

    # Release notes open with what only fits the GitHub release: the installer
    # download, its steps, and the table of release files. CurseForge forbids
    # links to downloads elsewhere, so its changelog starts at the first
    # level-two heading, where the change sections begin. Notes without one
    # are used whole.
    $notes = ([string]$release.body) -replace "`r`n", "`n"
    $firstSection = [regex]::Match($notes, '(?m)^## ')
    $changelog = if ($firstSection.Success) { $notes.Substring($firstSection.Index) } else { $notes }
    $changelog = $changelog.TrimEnd()
    # Notes without a level-two heading, or with the installer steps under
    # one, would carry the download link into the changelog.
    $downloadLink = [regex]::Match($changelog, '\S*/releases/download/\S*')
    if ($downloadLink.Success) {
        throw "The CurseForge changelog for '$Tag' would contain the download link '$($downloadLink.Value)', which CurseForge forbids. Keep download links above the first '## ' heading of the release notes."
    }
    if ($changelog -and $Repository) {
        $changelog += "`n`nIssue and pull request numbers refer to " +
            "[github.com/$Repository](https://github.com/$Repository)."
    }

    if ($GitHubOutput) {
        # The notes are free text, so they go between a delimiter no notes can
        # contain; a line such as "matrix=..." inside them stays changelog text.
        $delimiter = "changelog_$([guid]::NewGuid().ToString('N'))"
        $lines = @(
            "matrix=$matrix"
            "releaseType=$releaseType"
            "changelog<<$delimiter"
            $changelog
            $delimiter
        )
        $outputPath = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($GitHubOutput)
        [System.IO.File]::AppendAllText(
            $outputPath,
            (($lines -join "`n") + "`n"),
            (New-Object System.Text.UTF8Encoding $false))
    }

    $kind = if ($release.isDraft) { 'Draft release' } else { 'Release' }
    [Console]::Out.WriteLine(
        "$kind $Tag uploads as '$releaseType' for Minecraft ${minecraftVersion}: " +
        (($uploads | ForEach-Object { $_.file }) -join ', '))
} catch {
    # One unwrapped line, so the Actions log shows the whole reason as an error.
    [Console]::Out.WriteLine("::error::$($_.Exception.Message)")
    exit 1
}
