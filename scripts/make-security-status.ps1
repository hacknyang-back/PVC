# Builds the public verification record the app shows (app/src/main/assets/security_status.json)
# from docs/testing/security_status.source.json, adding the app version, the commit and the unit
# test count from the last test run. Run after `gradlew :app:testDebugUnitTest`, before building
# the APK that ships. Nothing here decides a status: those are copied from TEST_MATRIX.md by hand
# into the source file, and a test count is only written when the last run had no failures.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$src = Get-Content -Raw -Encoding UTF8 (Join-Path $root 'docs\testing\security_status.source.json') | ConvertFrom-Json

$results = Join-Path $root 'app\build\test-results\testDebugUnitTest'
$tests = 0; $failed = 0
Get-ChildItem $results -Filter 'TEST-*.xml' | ForEach-Object {
    [xml]$x = Get-Content -Raw $_.FullName
    $tests += [int]$x.testsuite.tests
    $failed += [int]$x.testsuite.failures + [int]$x.testsuite.errors
}
if ($tests -eq 0) { throw 'No unit test results. Run gradlew :app:testDebugUnitTest first.' }
if ($failed -gt 0) { throw "Last test run had $failed failures; not writing a record." }

$gradle = Get-Content -Raw (Join-Path $root 'app\build.gradle.kts')
$version = [regex]::Match($gradle, 'versionName\s*=\s*"([^"]+)"').Groups[1].Value
$git = 'C:\Program Files\Git\cmd\git.exe'
$commit = (& $git -C $root rev-parse --short HEAD).Trim()

$out = [ordered]@{
    version = $version
    commit = $commit
    checked_on = $src.checked_on
    unit_tests = $tests
    claims = $src.claims
    areas = $src.areas
    fixed = $src.fixed
}
$dir = Join-Path $root 'app\src\main\assets'
New-Item -ItemType Directory -Force $dir | Out-Null
$json = $out | ConvertTo-Json -Depth 6
[IO.File]::WriteAllText((Join-Path $dir 'security_status.json'), $json, (New-Object Text.UTF8Encoding $false))
"security_status.json: version $version, commit $commit, $tests tests"
