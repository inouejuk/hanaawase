# Offline entry point for local verification. Run with -NoProfile -File.
[CmdletBinding()]
param(
    [Parameter(Position=0)]
    [ValidateSet('Check','Focus','Maven','Phase1','Node','All','Distribution')]
    [string]$Task = 'Check',
    [ValidatePattern('^[A-Za-z][A-Za-z0-9_]*Test(,[A-Za-z][A-Za-z0-9_]*Test)*$')]
    [string]$Tests
)

$ErrorActionPreference = 'Stop'
if (($Task -eq 'Focus') -ne [bool]$Tests) { throw 'Use -Tests ClassTest,OtherTest only with Focus.' }
$root = Split-Path -Parent $PSScriptRoot
$windows = [Environment]::OSVersion.Platform -eq 'Win32NT'
$separator = [IO.Path]::PathSeparator
$runs = Join-Path $root 'build/phase2-verification/runs'
$distribution = $Task -in 'Check','All','Distribution'
$environment = @{}

function Set-VerificationVariable([string]$Name, [string]$Value) {
    if (!$environment.ContainsKey($Name)) { $environment[$Name] = [Environment]::GetEnvironmentVariable($Name) }
    [Environment]::SetEnvironmentVariable($Name, $Value)
}

function Find-VerificationTool([string]$Local, [string]$Command) {
    if (Test-Path -LiteralPath $Local -PathType Leaf) { return (Resolve-Path -LiteralPath $Local).Path }
    return (Get-Command $Command -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
}

function Test-VerificationDirectory([string]$Directory) {
    $folder = New-Item -ItemType Directory -Path $Directory -Force
    $file = Join-Path $folder.FullName ([IO.Path]::GetRandomFileName())
    $probe = [IO.FileStream]::new($file, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write,
        [IO.FileShare]::None, 4096, [IO.FileOptions]::DeleteOnClose)
    try { $probe.WriteByte(1) } finally { $probe.Dispose() }
}

function Get-VerificationHashes([string[]]$Paths) {
    Get-ChildItem -LiteralPath $Paths -File -Recurse | Sort-Object FullName | ForEach-Object {
        $relative = $_.FullName.Substring($root.Length + 1).Replace('\','/')
        (Get-FileHash -Algorithm SHA256 -LiteralPath $_.FullName).Hash + '  ' + $relative
    }
}

function Invoke-VerificationTool([string]$Name, [string]$Command, [string[]]$Arguments) {
    $log = Join-Path $run "$Name.log"
    $errors = Join-Path $run "$Name.stderr.log"
    "$Command $Arguments" | Add-Content -LiteralPath "$run/commands.log" -Encoding UTF8
    Write-Host "Running $Name"
    # Windows PowerShell 5.1 treats native stderr as error records. Keep the
    # two streams separate and judge the native program by its exit status.
    $ErrorActionPreference = 'Continue'
    & $Command @Arguments > $log 2> $errors
    $code = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    if ($code -ne 0 -or !(Test-Path -LiteralPath $log -PathType Leaf)) {
        Get-Content -LiteralPath $log,$errors -Tail 12 | Write-Host
        throw "$Name failed (exit $code). See $run"
    }
}

function Save-VerificationReports([switch]$Distribution) {
    $kind = if ($Distribution) { 'failsafe' } else { 'surefire' }
    $summary = Join-Path $run "$kind-summary.log"
    & ./scripts/verify-ci-reports.ps1 -Distribution:$Distribution -Suites $suites > $summary
    $counts = Get-Content -LiteralPath $summary -TotalCount 1
    Write-Host "$kind $counts"
}

Push-Location -LiteralPath $root
$guard = $null
$run = $null
try {
    New-Item -ItemType Directory -Path $runs -Force | Out-Null
    # The handle is shared by all sessions in this checkout. The OS releases
    # it on process exit. Do not touch database or application lock files.
    $guard = [IO.FileStream]::new((Join-Path $runs 'active.lock'), [IO.FileMode]::OpenOrCreate,
        [IO.FileAccess]::Write, [IO.FileShare]::None, 4096, [IO.FileOptions]::DeleteOnClose)
    $temporary = Join-Path $root 'build/tmp/verification'
    foreach ($folder in @($temporary, 'build/tmp/junit', 'build/tmp/phase1', 'target')) {
        Test-VerificationDirectory $folder
    }
    foreach ($key in 'TEMP','TMP','TMPDIR') { Set-VerificationVariable $key $temporary }
    $inputs = @('src','scripts','pom.xml','.github/workflows/ci.yml','.mvn/wrapper/maven-wrapper.properties',
        'dependencies.ps1','development.ps1','build.ps1','samples','examples','img/cards',
        'db/migrations','db/verify-schema.mjs','hanafuda_cards.csv','hanafuda_cards.sql')
    $jar = 'target/hanaawase-1.0.0.jar'
    $artifacts = @($jar, 'target/classes', 'target/test-classes')
    $suites = $null
    $mavenOptions = @('-o','-B','-ntp')

    if ($Task -ne 'Node') {
        $jdk = $env:JAVA_HOME
        if ($windows -and (Test-Path -LiteralPath 'build/tools/jdk-21.0.13.1+2/bin/javac.exe')) {
            $jdk = Join-Path $root 'build/tools/jdk-21.0.13.1+2'
        }
        if ($jdk) {
            Set-VerificationVariable JAVA_HOME $jdk
            Set-VerificationVariable PATH ((Join-Path $jdk 'bin') + $separator + $env:PATH)
        }
        $compiler = (Get-Command javac -CommandType Application | Select-Object -First 1).Source
        $version = & $compiler -version
        if ($LASTEXITCODE -or $version -notmatch '^javac 21(\.|$)') { throw "JDK 21 required. Found $version" }
        Write-Host "$version ($compiler)"
    }
    if ($Task -in 'Check','All','Phase1') {
        . ./dependencies.ps1
        $dependencies = @(Get-HanaDependencies -Offline)
        Write-Host "Phase1 verified dependencies $($dependencies.Count)"
    }
    if ($Task -in 'Check','All','Node') {
        $node = if ($windows) { Find-VerificationTool 'build/tools/node-v22.22.0-win-x64/node.exe' 'node' }
                else { (Get-Command node -CommandType Application | Select-Object -First 1).Source }
        $nodeVersion = & $node --version
        if ($LASTEXITCODE -or [version]$nodeVersion.TrimStart('v') -lt [version]'22.13') { throw 'Node 22.13 or later required' }
        Write-Host "Node $nodeVersion ($node)"
    }
    if ($Task -notin 'Phase1','Node') {
        $launcher = if ($windows) { 'mvn.cmd' } else { 'mvn' }
        $maven = Find-VerificationTool "build/tools/apache-maven-3.9.11/bin/$launcher" $launcher
        $repo = Join-Path $root 'build/ci-m2'
        if (!(Test-Path -LiteralPath $repo -PathType Container)) { $repo = Join-Path $HOME '.m2/repository' }
        if (!(Test-Path -LiteralPath $repo -PathType Container)) { throw 'Offline Maven repository missing. See ci-setup.md.' }
        $mavenOptions += "-Dmaven.repo.local=$repo"
        $mavenHome = Join-Path $root 'build/phase2-verification/maven-home'
        Test-VerificationDirectory $mavenHome
        Set-VerificationVariable MAVEN_OPTS ($env:MAVEN_OPTS + ' "-Duser.home=' + $mavenHome + '" "-Djava.io.tmpdir=' + $temporary + '"')
        $mavenVersion = & $maven @mavenOptions -version
        if ($LASTEXITCODE -or !($mavenVersion -match 'Apache Maven 3\.9\.11\b')) { throw 'Maven 3.9.11 required. See ci-setup.md.' }
        Write-Host "Maven 3.9.11 ($maven) offline repository $repo"
        if (!$windows -and $Task -ne 'Focus') {
            $suites = (Get-Content -LiteralPath scripts/ubuntu-suites.txt) -join ','
            if (!$suites) { throw 'Missing Ubuntu regression suites' }
            $mavenOptions += "-Dtest=$suites"
        }
    }
    if ($distribution) {
        $mavenOptions += '-Pdistribution'
        $browserDir = Join-Path $root 'build/ci-browsers'
        $shells = @(Get-ChildItem -LiteralPath $browserDir -Filter 'chrome-headless-shell*' -File -Recurse |
            Where-Object Name -In 'chrome-headless-shell','chrome-headless-shell.exe')
        if ($shells.Count -ne 1) { throw 'Expected one fixed Chromium headless shell. See ci-setup.md.' }
        Set-VerificationVariable PLAYWRIGHT_BROWSERS_PATH $browserDir
        Set-VerificationVariable PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD '1'
        $inputs += $shells[0].FullName
        Write-Host "Chromium $($shells[0].FullName)"
        if ($windows) {
            $previous = 'build/previous-distribution/target/hanaawase-1.0.0.jar'
            if (!(Test-Path -LiteralPath $previous)) { $previous = 'build/phase2-verification/step06/previous/target/hanaawase-1.0.0.jar' }
            if (!(Test-Path -LiteralPath $previous -PathType Leaf)) { throw 'STEP05-5 JAR missing. See ci-setup.md.' }
            $inputs += $previous
            $mavenOptions += "-Dhanaawase.previousJar=$((Resolve-Path -LiteralPath $previous).Path)"
            Write-Host "STEP05-5 $previous"
        } else {
            $mavenOptions += '-Dit.test=DistributionResourcesIT,DistributionProcessIT,DistributionBrowserIT'
        }
    }

    $source = Get-VerificationHashes $inputs
    if ($Task -eq 'Check') {
        $last = Get-ChildItem -LiteralPath $runs -Directory -Filter '*-All' | Sort-Object Name -Descending | Select-Object -First 1
        if ($last -and (Test-Path -LiteralPath "$($last.FullName)/source.sha256")) {
            $state = Get-Content -LiteralPath (Join-Path $last.FullName 'status.txt') -TotalCount 1
            $saved = Get-Content -LiteralPath (Join-Path $last.FullName 'source.sha256') -Encoding UTF8
            $same = !(Compare-Object $source $saved)
            Write-Host "Latest All $state, same inputs=$same ($($last.FullName))"
        } elseif ($last) {
            Write-Host "Incomplete All ($($last.FullName))"
        }
        Write-Host 'Environment check passed. No tests executed.'
        return
    }
    if ($Task -eq 'Focus') {
        $known = Get-ChildItem -LiteralPath src/test/java -Recurse -Filter '*Test.java' | ForEach-Object BaseName
        foreach ($name in $Tests.Split(',')) {
            if ($name -cnotin $known) { throw "Unknown test class $name" }
        }
    }
    if ($Task -eq 'Distribution') {
        if (!(Test-Path -LiteralPath target/verification.sha256)) { throw 'Run All before retrying Distribution.' }
        $baseline = Get-Content -LiteralPath target/verification.sha256 -Encoding UTF8
        if (Compare-Object $baseline ($source + (Get-VerificationHashes $artifacts))) {
            throw 'Inputs or compiled artifacts changed. Run All.'
        }
    }

    $run = (New-Item -ItemType Directory -Path (Join-Path $runs ((Get-Date -Format 'yyyyMMdd-HHmmss-fff') + "-$Task"))).FullName
    Write-Host "Evidence $run"
    $stateFile = Join-Path $run 'status.txt'
    'RUNNING' | Set-Content -LiteralPath $stateFile
    "Started $(Get-Date -Format o)", "Task $Task $Tests", "PowerShell $($PSVersionTable.PSVersion)",
        "Java $version $compiler", "Node $nodeVersion $node", $mavenVersion |
        Set-Content -LiteralPath "$run/environment.log" -Encoding UTF8
    $source | Set-Content -LiteralPath (Join-Path $run 'source.sha256') -Encoding UTF8
    if ($Task -in 'All','Maven','Distribution','Focus') {
        $goals = switch ($Task) {
            'Focus' { "-Dtest=$Tests"; 'test' }
            'Distribution' { 'failsafe:integration-test'; 'failsafe:verify' }
            default { 'clean'; 'verify' }
        }
        try {
            Invoke-VerificationTool 'maven' $maven ($mavenOptions + $goals)
        } finally {
            if ($Task -eq 'All' -and (Select-String -LiteralPath "$run/maven.log" -Quiet -Pattern '--- failsafe:.*:integration-test ')) {
                $source + (Get-VerificationHashes $artifacts) | Set-Content -LiteralPath target/verification.sha256 -Encoding UTF8
            }
            if ($Task -ne 'Focus') {
                $reports = if ($Task -eq 'Distribution') { 'failsafe','distribution' } elseif ($Task -eq 'All') { 'surefire','failsafe','distribution' } else { 'surefire' }
                foreach ($kind in $reports) {
                    $folder = "target/$kind-reports"
                    if (Test-Path -LiteralPath $folder) { Copy-Item -LiteralPath $folder -Destination $run -Recurse }
                }
            }
        }
        if ($Task -in 'All','Maven') { Save-VerificationReports }
        if ($distribution) { Save-VerificationReports -Distribution }
        if ($Task -eq 'Focus') {
            Write-Host "Focus $Tests"
            $summary = (Select-String -LiteralPath "$run/maven.log" -Pattern 'Tests run:' | Select-Object -Last 1).Line
            if ($summary -notmatch 'Tests run: [1-9][0-9]*, Failures: 0, Errors: 0, Skipped: 0\b') {
                throw "Missing or incomplete focused tests. See $run"
            }
            Write-Host $summary
        }
    }
    if ($Task -in 'All','Phase1') {
        $shell = if ($windows) { 'powershell.exe' } else { 'pwsh' }
        Invoke-VerificationTool 'phase1' $shell @('-NoProfile','-NonInteractive','-File','./build.ps1','-Verify','-Offline')
    }
    if ($Task -in 'All','Node') {
        Invoke-VerificationTool 'node' $node @('scripts/verify-node.mjs')
    }
    if (Compare-Object $source (Get-VerificationHashes $inputs)) { throw 'Verification inputs changed during the run' }
    "Finished $(Get-Date -Format o)" | Add-Content -LiteralPath "$run/environment.log" -Encoding UTF8
    'PASS' | Set-Content -LiteralPath $stateFile
    Write-Host "PASS $Task"
} catch {
    if ($run) { 'FAIL' | Set-Content -LiteralPath $stateFile }
    throw
} finally {
    if ($guard) { $guard.Dispose() }
    foreach ($name in $environment.Keys) { [Environment]::SetEnvironmentVariable($name, $environment[$name]) }
    Pop-Location
}
