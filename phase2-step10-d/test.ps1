# Offline regression for a freshly prepared packet. Run separately from field testing.
param([Parameter(Mandatory)][ValidatePattern('^\d{8}-\d{4}$')][string]$RunId)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$relative = "build\phase2-verification\step10-d\$RunId\packet"
$packet = "$root\$relative"
$kit = "$packet\kit"
$zip = "step10-d-$RunId-windows.zip"
$tag = Get-Date -Format 'yyyyMMdd-HHmmss-fff'
$out = (New-Item -ItemType Directory "$packet\..\regression-$tag").FullName
$env:TEMP = $env:TMP = $env:TMPDIR = [IO.Directory]::CreateDirectory("$out\tmp").FullName
foreach ($key in 'JAVA_TOOL_OPTIONS','_JAVA_OPTIONS','JDK_JAVA_OPTIONS') {
    [Environment]::SetEnvironmentVariable($key,$null,'Process')
}
"$(Get-Date -Format o) evidence=$out"
if ((Get-FileHash "$packet\$zip").Hash -ne (Get-Content "$packet\$zip.sha256").Split(' ')[0]) { throw 'ZIP SHA-256' }
$cp = "$kit\verify;$kit\verify\sqlite-jdbc-3.50.3.0.jar;$kit\verify\jackson-core-2.21.4.jar"
& "$kit\jdk-21.0.13.1+2\bin\java.exe" "-Duser.home=$out" "-Djava.io.tmpdir=$env:TEMP" "-Dorg.sqlite.tmpdir=$env:TEMP" -cp $cp "$PSScriptRoot\FieldDatabaseTest.java" $packet "$out\exports" $zip |
    Tee-Object -FilePath "$out\database.log"
if ($LASTEXITCODE) { throw 'DB or ZIP test failed' }

# Tamper only with new copies. A failure must name the affected file and precede Check success.
$trial = (New-Item -ItemType Directory "$root\build\tmp\d-$tag").FullName
$copy = "$trial\$relative\kit"
[void][IO.Directory]::CreateDirectory($copy)
foreach ($name in 'field.ps1','files.csv','hanaawase-1.0.0.jar','book.html') {
    [IO.File]::Copy("$kit\$name","$copy\$name",$false)
}
function Test-FieldRefusal($name,$pattern) {
    $ErrorActionPreference = 'Continue'
    & powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File "$copy\field.ps1" Check PC2 > "$out\$name.log" 2> "$out\$name.stderr"
    $exitCode = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    if (!$exitCode -or (Select-String "$out\$name.log" -Pattern 'SHA-256 OK' -Quiet) -or
        !(Select-String "$out\$name.stderr" -Pattern $pattern -Quiet)) { throw "Wrong result for $name" }
    "$name rejected exit=$exitCode" | Tee-Object -FilePath "$out\refusals.log" -Append
}
Push-Location -LiteralPath $trial
try {
    [IO.File]::AppendAllText("$copy\book.html",'changed')
    Test-FieldRefusal book 'book\.html'
    [IO.File]::AppendAllText("$copy\files.csv","bad,000")
    Test-FieldRefusal manifest 'files\.csv'
    [IO.File]::AppendAllText("$copy\hanaawase-1.0.0.jar",'changed')
    Test-FieldRefusal jar 'hanaawase-1\.0\.0\.jar'
} finally { Pop-Location }
"$(Get-Date -Format o) PASS isolated copies=$trial"
