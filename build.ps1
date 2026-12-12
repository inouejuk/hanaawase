param([switch]$Verify, [switch]$Offline)

$ErrorActionPreference = 'Stop'
$projectRoot = $PSScriptRoot
. (Join-Path $projectRoot 'development.ps1')
$javaOptions = @(Get-HanaDevelopmentJavaOptions -Purpose phase1 -IsolatedUserHome:$Verify)
$compilerJavaOptions = @($javaOptions | ForEach-Object { '-J' + $_ })
. (Join-Path $projectRoot 'dependencies.ps1')
$dependencyPath = (Get-HanaDependencies -Offline:$Offline) -join [System.IO.Path]::PathSeparator
$mainOutput = Join-Path $projectRoot 'build/classes'
$testOutput = Join-Path $projectRoot 'build/test-classes'
New-Item -ItemType Directory -Force -Path $mainOutput | Out-Null
# This entry point builds the Phase1 CLI only. Maven builds/tests the Web application.
$sources = @(Get-ChildItem -LiteralPath (Join-Path $projectRoot 'src/main/java') -Recurse -Filter '*.java' | Where-Object { $_.FullName -notmatch '[\\/]jp[\\/]hanaawase[\\/]web[\\/]' } | ForEach-Object FullName)
& javac @compilerJavaOptions --release 21 -encoding UTF-8 -Xlint:all -Werror -cp $dependencyPath -d $mainOutput @sources
if ($LASTEXITCODE -ne 0) { throw 'Java compilation failed' }
Write-Output 'Java 21 compilation passed.'
if (-not $Verify) { return }

# Test bridge only: translate JSON fixtures into typed TSV for the Java core.
# Production JSON parsing and persistence are tested separately by PersistenceVerification.
$utf8 = New-Object System.Text.UTF8Encoding($false)
$samplesRoot = Join-Path $projectRoot 'samples'
$manifest = Get-Content -LiteralPath (Join-Path $samplesRoot 'manifest.json') -Raw -Encoding UTF8 | ConvertFrom-Json
$context = Get-Content -LiteralPath (Join-Path $samplesRoot $manifest.context) -Raw -Encoding UTF8 | ConvertFrom-Json
$lines = New-Object 'System.Collections.Generic.List[string]'
foreach ($player in $context.players) {
    $lines.Add((@('C', $context.gameId, $context.totalRounds, $player.playerId, $player.seatNo) -join "`t"))
}
$units = Get-Content -LiteralPath (Join-Path $samplesRoot $manifest.yakuCases) -Raw -Encoding UTF8 | ConvertFrom-Json
foreach ($case in $units.cases) {
    $expected = $case.expected
    $lines.Add((@('U', $case.id, ($case.cardIds -join ','), $expected.cardCount, $expected.cardPoints,
        ($expected.establishedYaku -join ','), ($expected.appliedYaku -join ','), $expected.yakuPoints) -join "`t"))
}
foreach ($case in $manifest.validRounds) {
    $inputData = Get-Content -LiteralPath (Join-Path $samplesRoot $case.input) -Raw -Encoding UTF8 | ConvertFrom-Json
    $expected = Get-Content -LiteralPath (Join-Path $samplesRoot $case.expected) -Raw -Encoding UTF8 | ConvertFrom-Json
    foreach ($player in $inputData.capturedCards) {
        $row = $expected.results | Where-Object { $_.playerId -eq $player.playerId }
        $highest = @($expected.highestScorers | Where-Object { $_.playerId -eq $player.playerId }).Count -gt 0
        $lines.Add((@('R', $case.id, $inputData.gameId, $inputData.roundNo, $player.playerId, $row.seatNo,
            ($player.cardIds -join ','), $row.cardCount, $row.cardPoints, ($row.establishedYaku -join ','),
            ($row.appliedYaku -join ','), $row.yakuPoints, $row.roundScore, $highest) -join "`t"))
    }
}
$typedInvalidCases = @('duplicate-within', 'duplicate-across', 'missing-card', 'unknown-card',
    'duplicate-player', 'unregistered-player', 'only-two-players', 'round-out-of-range')
foreach ($case in $manifest.invalidRounds) {
    if ($case.id -notin $typedInvalidCases) { continue }
    $inputData = Get-Content -LiteralPath (Join-Path $samplesRoot $case.input) -Raw -Encoding UTF8 | ConvertFrom-Json
    foreach ($player in $inputData.capturedCards) {
        $lines.Add((@('I', $case.id, $inputData.gameId, $inputData.roundNo, $player.playerId,
            ($player.cardIds -join ',')) -join "`t"))
    }
}
$fixturePath = Join-Path $projectRoot 'build/scoring-fixtures.tsv'
[System.IO.File]::WriteAllLines($fixturePath, $lines, $utf8)
New-Item -ItemType Directory -Force -Path $testOutput | Out-Null
$testSources = @(Get-ChildItem -LiteralPath (Join-Path $projectRoot 'src/test/java') -Recurse -Filter '*.java' | Where-Object { $_.FullName -notmatch '[\\/]jp[\\/]hanaawase[\\/]web[\\/]' } | ForEach-Object FullName)
& javac @compilerJavaOptions --release 21 -encoding UTF-8 -Xlint:all -Werror -cp ($mainOutput + [System.IO.Path]::PathSeparator + $dependencyPath) -d $testOutput @testSources
if ($LASTEXITCODE -ne 0) { throw 'Verification harness compilation failed' }
$classPath = $mainOutput + [System.IO.Path]::PathSeparator + $testOutput + [System.IO.Path]::PathSeparator + $dependencyPath
& java @javaOptions -cp $classPath jp.hanaawase.scoring.ScoringVerification (Join-Path $projectRoot 'hanafuda_cards.csv') $fixturePath
if ($LASTEXITCODE -ne 0) { throw 'Java scoring verification failed' }
& java @javaOptions -cp $classPath jp.hanaawase.scoring.ScoringContractVerification (Join-Path $projectRoot 'hanafuda_cards.csv') (Join-Path $projectRoot 'build/contract-fixtures')
if ($LASTEXITCODE -ne 0) { throw 'STEP 4 scoring contract verification failed' }
& java @javaOptions -cp $classPath jp.hanaawase.persistence.PersistenceVerification $projectRoot (Join-Path $projectRoot 'build')
if ($LASTEXITCODE -ne 0) { throw 'STEP 5 SQLite integration verification failed' }
