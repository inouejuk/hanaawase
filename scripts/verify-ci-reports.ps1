param([switch]$Distribution, [string]$Suites)

$ErrorActionPreference = 'Stop'
$reportDir = if ($Distribution) { 'target/failsafe-reports' } else { 'target/surefire-reports' }
$reports = @(Get-ChildItem -LiteralPath $reportDir -Filter 'TEST-*.xml' | ForEach-Object {
    ([xml](Get-Content -LiteralPath $_.FullName -Raw -Encoding UTF8)).testsuite
})
if (!$reports.Count) { throw "No JUnit XML reports in $reportDir" }

$windows = [Environment]::OSVersion.Platform -eq 'Win32NT'
$windowsOnly = @('DatabaseUsageRegistryTest', 'RecoveryCommandTest', 'RegistryRecoveryTest')
$expectedSuites = if ($Distribution) {
    'DistributionResourcesIT', 'DistributionProcessIT', 'DistributionBrowserIT'
    if ($windows) { 'WindowsDistributionIT' }
} else {
    if ($Suites) { $Suites.Split(',') }
    else { Get-ChildItem -LiteralPath 'src/test/java' -Filter '*Test.java' -Recurse | ForEach-Object BaseName }
}

$byName = @{}
foreach ($suite in $reports) {
    $simpleName = $suite.name.Split('.')[-1].Split('$')[0]
    if (!$byName.ContainsKey($simpleName)) { $byName[$simpleName] = @() }
    $byName[$simpleName] += $suite
    $tests = [int]$suite.tests
    $skipped = [int]$suite.skipped
    if ($skipped -and ($Distribution -or $Suites -or $windows -or $simpleName -notin $windowsOnly -or $skipped -ne $tests)) {
        throw "Unexpected skipped tests in $($suite.name) ($skipped / $tests)"
    }
}
foreach ($name in $expectedSuites) {
    if (!$byName.ContainsKey($name)) { throw "Missing JUnit suite $name" }
    $tests = ($byName[$name] | ForEach-Object { [int]$_.tests } | Measure-Object -Sum).Sum
    if (!$tests) { throw "No tests in $name" }
}
$totals = [ordered]@{}
foreach ($field in @('tests', 'failures', 'errors', 'skipped')) {
    $totals[$field] = ($reports | ForEach-Object { [int]$_.$field } | Measure-Object -Sum).Sum
}
$summary = $totals | ConvertTo-Json -Compress
Write-Output $summary
if ($totals.failures -or $totals.errors -or $totals.tests -eq $totals.skipped) { throw 'JUnit verification failed' }

if ($Distribution) {
    if ('packagedRoundCommitAndRestart' -notin $byName['DistributionBrowserIT'].testcase.name) {
        throw 'Missing S05/S06 packaged browser check'
    }
    if (($byName['DistributionBrowserIT'] | ForEach-Object { [int]$_.tests } | Measure-Object -Sum).Sum -lt 1) {
        throw 'No Playwright tests executed'
    }
    Get-Content -LiteralPath 'target/distribution-reports/browser-version.txt','target/distribution-reports/jar.sha256'
} else {
    if ('lastSaveLinkIsOwnerOnlyAndReadingItDoesNotExtendTheLease' -notin $byName['RoundCommitServiceTest'].testcase.name) {
        throw 'Missing SAVE_NEW inquiry regression'
    }
    if (!$Suites -and $totals.tests -lt 632) { throw 'JUnit regression count fell below the STEP05-5 baseline' }
    $phase1 = $byName['Phase1RegressionTest']
    if ([int]$phase1.tests -ne 3 -or [int]$phase1.skipped -ne 0) { throw 'Phase1 bridge did not run all three verifications' }
    foreach ($case in $phase1.testcase) {
        $stdout = $case.SelectSingleNode('system-out')
        if ($stdout) { Write-Output $stdout.InnerText }
        'Phase1: ' + $case.name + ' PASS'
    }
}
if ($env:GITHUB_ACTIONS -eq 'true') { Write-Output "::notice title=JUnit ${reportDir}::$summary" }
