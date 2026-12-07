# Development launcher only. java -jar retains the normal application settings.
$ErrorActionPreference = 'Stop'
$projectRoot = $PSScriptRoot
$jarPath = Join-Path $projectRoot 'target/hanaawase-1.0.0.jar'
if (-not (Test-Path -LiteralPath $jarPath)) { throw 'Build the application with Maven verify first.' }
. (Join-Path $projectRoot 'development.ps1')
$javaOptions = @(Get-HanaDevelopmentJavaOptions -Purpose web)
$tomcatBase = Join-Path $projectRoot 'build/tmp/web/tomcat'
$logPath = Join-Path $projectRoot 'build/logs/development-server.log'
New-Item -ItemType Directory -Force -Path $tomcatBase,(Split-Path $logPath) | Out-Null
& java @javaOptions -jar $jarPath ('--server.tomcat.basedir=' + $tomcatBase) ('--logging.file.name=' + $logPath)
exit $LASTEXITCODE
