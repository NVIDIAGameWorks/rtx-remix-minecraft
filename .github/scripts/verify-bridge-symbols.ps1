# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

$ErrorActionPreference = 'Stop'
foreach ($arch in 'win64', 'arm64') {
    $bridge = "build/native/$arch/remixbridge"
    $dll = Get-Item -LiteralPath "$bridge.dll"
    $pdb = Get-Item -LiteralPath "$bridge.pdb"

    $pe = [System.Reflection.PortableExecutable.PEReader]::new($dll.OpenRead())
    try {
        $entry = $pe.ReadDebugDirectory() | Where-Object Type -eq CodeView | Select-Object -First 1
        if ($null -eq $entry) { throw "Missing CodeView debug information in $dll" }
        $codeView = $pe.ReadCodeViewDebugDirectoryData($entry)
    } finally {
        $pe.Dispose()
    }

    $summary = llvm-pdbutil dump -summary $pdb.FullName
    if ($LASTEXITCODE -ne 0) { throw "Cannot read debug information from $pdb" }
    $fields = $summary.Trim()
    $guid = $codeView.Guid.ToString('B')
    $age = $codeView.Age
    if ($fields -notcontains "GUID: $guid" -or $fields -notcontains "Age: $age") {
        throw "$pdb does not match $dll (expected GUID $guid, age $age)"
    }
    Write-Host "$arch bridge symbols match (GUID $guid, age $age)"
}
