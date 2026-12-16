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
    if ('editBrowserUsesTheSameInputWithoutNormalNavigation' -notin $byName['DistributionBrowserIT'].testcase.name) {
        throw 'Missing browser coverage for EDIT cancellation and game results'
    }
    if ('packagedRoundCommitAndRestart' -notin $byName['DistributionBrowserIT'].testcase.name) {
        throw 'Missing S05/S06 packaged browser check'
    }
    if ($windows -and 'packagedFullGameAndResume' -notin $byName['DistributionBrowserIT'].testcase.name) {
        throw 'Missing packaged 12-round game and restart check'
    }
    if ($windows -and 'packagedSubstitutionAndReturn' -notin $byName['DistributionBrowserIT'].testcase.name) {
        throw 'Missing packaged S12 substitution, return and restart check'
    }
    if ($windows -and 'packagedRoundEditAndRestart' -notin $byName['DistributionBrowserIT'].testcase.name) {
        throw 'Missing packaged edit, return and restart check'
    }
    if ($windows -and 'packagedRoundDeletionAndRefill' -notin $byName['DistributionBrowserIT'].testcase.name) {
        throw 'Missing packaged deletion, gap refill and restart check'
    }
    if (($byName['DistributionBrowserIT'] | ForEach-Object { [int]$_.tests } | Measure-Object -Sum).Sum -lt 1) {
        throw 'No Playwright tests executed'
    }
    Get-Content -LiteralPath 'target/distribution-reports/browser-version.txt','target/distribution-reports/jar.sha256'
} else {
    if ('separatesActualAppearancesFromMembershipsAcrossGames' -notin $byName['PlayerHistoryTest'].testcase.name -or
            'averagesUseAllAppearancesAcrossGamesIncludingZeroScores' -notin $byName['PlayerSummariesTest'].testcase.name) {
        throw 'Missing personal score and appearance regressions'
    }
    if ($windows -and 'editsAndDeletionRefreshTotalsCountsAndRoleHistory' -notin $byName['PersonalStatsMvcTest'].testcase.name) {
        throw 'Missing S13 edit and deletion regression'
    }
    if ('historyUsesOnlyTheSuppliedTransactionAndNeverCommitsIt' -notin $byName['GameHistoryTest'].testcase.name) {
        throw 'Missing game history transaction regression'
    }
    if ('membershipChangeDuringCandidateReadIsInvisibleUntilSave' -notin $byName['GameResumeTest'].testcase.name) {
        throw 'Missing next-round snapshot regression'
    }
    if ('nextSnapshotFailureRollsBackTheEditAndProtectsBothDrafts' -notin $byName['EditCommitServiceTest'].testcase.name) {
        throw 'Missing SAVE_EDIT transaction and origin rollback check'
    }
    if ('approvedDiscardIsBoundToTargetAndRequiresCommit' -notin $byName['RoundDeleteServiceTest'].testcase.name -or
            'multipleGapsAndNoSavedRoundsKeepNumbersMembershipsAndTheOtherGame' -notin $byName['DeleteRoundPersistenceTest'].testcase.name) {
        throw 'Missing DELETE_ROUND consent and gap checks'
    }
    if ('nextSnapshotFailureRollsBackMembershipAndRebindsOldConfirmation' -notin $byName['SubstitutionTest'].testcase.name) {
        throw 'Missing S12 rollback regression'
    }
    if ($windows -and 'changeAndReplayPreserveUnrelatedCardsAndReturnToTheSameDraft' -notin $byName['SubstitutionMvcTest'].testcase.name) {
        throw 'Missing S12 MVC regression'
    }
    if ($windows -and 'fillingTwoBeforeFiveUsesTheFourthRoundsActualPlayerAndRequiresConfirmation' -notin $byName['GameResumeMvcTest'].testcase.name) {
        throw 'Missing gap and resumption regression'
    }
    if ($windows -and 'corruptEarlierRoundCannotCostTheOwnerTheirConfirmedInput' -notin $byName['GameResumeMvcTest'].testcase.name) {
        throw 'Missing draft protection on resumption failure'
    }
    if ($windows -and 'firstRoundAndHistoryKeepThePendingNewInputAndTheDatabaseIntact' -notin $byName['GameResultsMvcTest'].testcase.name) {
        throw 'Missing read-only game results regression'
    }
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
