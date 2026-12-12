# Pinned jars; use the local Maven cache first, otherwise download to build/deps.
function Get-HanaDependencies {
    param([switch]$Offline)
    $profileRoot = if ($env:USERPROFILE) { $env:USERPROFILE } else { $HOME }
    $specs = @(
        @('org/xerial/sqlite-jdbc/3.50.3.0/sqlite-jdbc-3.50.3.0.jar', 'A3F53A2AA15AE9425A9E793BBE9C8E5288FEBEB4B65EF5C1A4E80D4C2045CF08'),
        @('org/slf4j/slf4j-api/1.7.36/slf4j-api-1.7.36.jar', 'D3EF575E3E4979678DC01BF1DCCE51021493B4D11FB7F1BE8AD982877C16A1C0'),
        @('com/fasterxml/jackson/core/jackson-core/2.21.4/jackson-core-2.21.4.jar', '4B40A06396F239F8DE2DA57419ADDE6E94E5EDC18A2171D471EA05EEED4E5C2D'),
        @('com/fasterxml/jackson/core/jackson-databind/2.21.4/jackson-databind-2.21.4.jar', '3888E9E69AB66FBACAACC9AEA0E9FFBF15368288E4ACA468B024DBA11C09FBF9'),
        @('com/fasterxml/jackson/core/jackson-annotations/2.21/jackson-annotations-2.21.jar', '53CA085F4A150F703F49E1AABD935BD03B43E1EA3D55D135438292AF22CEF56B')
    )
    foreach ($spec in $specs) {
        $cached = Join-Path (Join-Path $profileRoot '.m2/repository') $spec[0]
        $projectJar = Join-Path (Join-Path $PSScriptRoot 'build/ci-m2') $spec[0]
        $downloaded = Join-Path (Join-Path $PSScriptRoot 'build/deps') ([System.IO.Path]::GetFileName($spec[0]))
        if ($Offline -and (Test-Path -LiteralPath $projectJar -PathType Leaf)) { $jar = $projectJar }
        elseif (Test-Path -LiteralPath $cached) { $jar = $cached }
        else {
            $jar = $downloaded
            if (-not (Test-Path -LiteralPath $jar)) {
                if ($Offline) { throw ('Dependency missing from offline caches: ' + $spec[0]) }
                New-Item -ItemType Directory -Force -Path (Split-Path $jar) | Out-Null
                Invoke-WebRequest -UseBasicParsing -Uri ('https://repo.maven.apache.org/maven2/' + $spec[0]) -OutFile $jar
            }
        }
        if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -ne $spec[1]) { throw ('Dependency checksum mismatch: ' + $jar) }
        Write-Output $jar
    }
}
