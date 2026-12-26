$ErrorActionPreference = "Stop"

$repoRoot = Resolve-Path (Join-Path $PSScriptRoot "..")
Set-Location $repoRoot

$branch = (git branch --show-current).Trim()
$sha = (git rev-parse HEAD).Trim()
$dirty = git status --porcelain

if ($branch -ne "android/room-v2-backup-v3") {
    Write-Error "Wrong branch: $branch. Checkout android/room-v2-backup-v3 first."
    exit 2
}
if ($dirty) {
    Write-Error "Working tree is not clean. Commit or stash local changes before running this batch."
    exit 2
}
if (-not (Test-Path ".\gradlew.bat")) {
    Write-Error "gradlew.bat was not found. Run this script from a complete Android repository checkout."
    exit 2
}

$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$outDir = Join-Path $repoRoot "test-results\room-v2-backup-v3-$sha-$stamp"
New-Item -ItemType Directory -Path $outDir -Force | Out-Null

$summary = New-Object System.Collections.Generic.List[string]
$summary.Add("NetCards++ Room v2 / Backup v3 verification")
$summary.Add("Branch: $branch")
$summary.Add("Commit SHA: $sha")
$summary.Add("Started: $(Get-Date -Format o)")
$summary.Add("GitHub Actions/CircleCI: NOT USED")

function Invoke-GradleBatch {
    param(
        [string]$Name,
        [string[]]$GradleArguments
    )

    $logPath = Join-Path $outDir "$Name.log"
    Write-Host "Running $Name ..."
    & ".\gradlew.bat" @GradleArguments 2>&1 | Tee-Object -FilePath $logPath | Out-Host
    $result = $LASTEXITCODE
    if ($result -eq 0) {
        $summary.Add("$Name : PASS (exit 0)")
    } else {
        $summary.Add("$Name : FAIL (exit $result)")
    }
    return $result
}

$testExit = Invoke-GradleBatch -Name "unit-and-robolectric-tests" -GradleArguments @(
    "testDebugUnitTest",
    "--no-daemon",
    "--console=plain"
)

$buildExit = Invoke-GradleBatch -Name "assemble-debug" -GradleArguments @(
    "assembleDebug",
    "--no-daemon",
    "--console=plain"
)

$schemaDir = Join-Path $repoRoot "app\schemas"
if (Test-Path $schemaDir) {
    $schemaFiles = Get-ChildItem -Path $schemaDir -Filter "*.json" -Recurse -File
    if ($schemaFiles.Count -gt 0) {
        $schemaOut = Join-Path $outDir "room-schemas"
        New-Item -ItemType Directory -Path $schemaOut -Force | Out-Null
        foreach ($schema in $schemaFiles) {
            $relative = $schema.FullName.Substring($schemaDir.Length).TrimStart("\")
            $destination = Join-Path $schemaOut $relative
            New-Item -ItemType Directory -Path (Split-Path $destination -Parent) -Force | Out-Null
            Copy-Item $schema.FullName $destination -Force
        }
        $summary.Add("Room schema JSON : GENERATED ($($schemaFiles.Count) file(s)); copied to room-schemas/")
    } else {
        $summary.Add("Room schema JSON : NOT GENERATED (no JSON files found under app/schemas)")
    }
} else {
    $summary.Add("Room schema JSON : NOT GENERATED (app/schemas directory missing)")
}

$summary.Add("Finished: $(Get-Date -Format o)")
$summary.Add("Test exit: $testExit")
$summary.Add("Build exit: $buildExit")
$summary | Set-Content -Path (Join-Path $outDir "SUMMARY.txt") -Encoding UTF8

Write-Host ""
Write-Host "Verification output: $outDir"
Write-Host "Commit SHA: $sha"
Write-Host "Test exit: $testExit | Build exit: $buildExit"

if ($testExit -ne 0 -or $buildExit -ne 0) {
    exit 1
}
exit 0
