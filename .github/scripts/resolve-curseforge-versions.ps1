# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

# Turns the game versions planned for one CurseForge upload into CurseForge's
# numeric ids, and stops the upload unless every one resolves to exactly one
# id. The upload action matches names itself but drops a name it cannot match
# and takes every version a name matches, so a file could go up without its
# loader tag or with another game's; it is given these ids instead. The two
# lists are CurseForge's /api/game/versions and /api/game/version-types
# replies, saved by the workflow. Runs under Windows PowerShell 5.1 and
# PowerShell 7.

[CmdletBinding()]
param(
    # Comma-separated names, each optionally "<version type>:<name>", as
    # plan-curseforge-upload.ps1 writes them.
    [Parameter(Mandatory)][string]$Requested,
    [Parameter(Mandatory)][string]$VersionsPath,
    [Parameter(Mandatory)][string]$VersionTypesPath,
    [string]$GitHubOutput
)

$ErrorActionPreference = 'Stop'

function Read-CurseForgeList {
    param([string]$Path, [string]$Description, [string[]]$Fields)
    $text = Get-Content -LiteralPath $Path -Raw -Encoding utf8
    # An error from the API is one object, not a list. The text decides,
    # because the two PowerShell editions hand back a one-entry list
    # differently.
    if ($text -notmatch '^\s*\[') {
        throw "$Description is not a list."
    }
    try {
        $reply = @($text | ConvertFrom-Json | ForEach-Object { $_ })
    } catch {
        throw "$Description is not valid JSON: $($_.Exception.Message)"
    }
    foreach ($entry in $reply) {
        foreach ($field in $Fields) {
            if ($null -eq $entry.PSObject.Properties[$field]) {
                throw "$Description has an entry without '$field'."
            }
        }
    }
    return $reply
}

try {
    $versions = @(Read-CurseForgeList $VersionsPath "CurseForge's game version list" `
            @('id', 'gameVersionTypeID', 'name', 'slug'))
    $versionTypes = @(Read-CurseForgeList $VersionTypesPath "CurseForge's version type list" `
            @('id', 'name', 'slug'))
    $typeNames = @{}
    foreach ($type in $versionTypes) { $typeNames[[string]$type.id] = [string]$type.name }

    $ids = @()
    foreach ($request in @($Requested.Split(',') | ForEach-Object { $_.Trim() } | Where-Object { $_ })) {
        $typeName, $name = if ($request.Contains(':')) { $request.Split(':', 2) } else { $null, $request }
        $candidates = @($versions | Where-Object { $_.name -ceq $name -or $_.slug -ceq $name })
        if ($typeName) {
            $types = @($versionTypes | Where-Object { $_.name -ceq $typeName -or $_.slug -ceq $typeName })
            if ($types.Count -ne 1) {
                throw "CurseForge lists $($types.Count) version types named '$typeName', needed for '$request'."
            }
            $candidates = @($candidates | Where-Object { $_.gameVersionTypeID -eq $types[0].id })
        }
        if ($candidates.Count -eq 0) {
            throw "CurseForge lists no game version '$request'."
        }
        if ($candidates.Count -gt 1) {
            $found = ($candidates | ForEach-Object { "$($_.id) ($($typeNames[[string]$_.gameVersionTypeID]))" }) -join ', '
            throw "CurseForge lists more than one game version '$request': $found. Name its version type."
        }
        $ids += [string]$candidates[0].id
    }
    if ($ids.Count -eq 0) {
        throw 'No game versions were requested.'
    }

    if ($GitHubOutput) {
        $outputPath = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($GitHubOutput)
        [System.IO.File]::AppendAllText(
            $outputPath,
            "ids=$($ids -join ',')`n",
            (New-Object System.Text.UTF8Encoding $false))
    }
    [Console]::Out.WriteLine("Game versions '$Requested' are CurseForge ids $($ids -join ', ').")
} catch {
    # One unwrapped line, so the Actions log shows the whole reason as an error.
    [Console]::Out.WriteLine("::error::$($_.Exception.Message)")
    exit 1
}
