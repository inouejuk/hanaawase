param(
    [Parameter(Mandatory=$true)][string]$Database,
    [Parameter(Mandatory=$true)][string]$Action,
    [switch]$Development,
    [Parameter(ValueFromRemainingArguments=$true)][string[]]$CommandArgs
)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false)
& (Join-Path $PSScriptRoot 'build.ps1') | Out-Host
. (Join-Path $PSScriptRoot 'dependencies.ps1')
$classPath = (Join-Path $PSScriptRoot 'build/classes') + [System.IO.Path]::PathSeparator + ((Get-HanaDependencies) -join [System.IO.Path]::PathSeparator)
if ($Action -eq 'init' -and (-not $CommandArgs)) { $CommandArgs = @($PSScriptRoot) }
$javaOptions = @()
if ($Development) {
    . (Join-Path $PSScriptRoot 'development.ps1')
    $javaOptions = @(Get-HanaDevelopmentJavaOptions -Purpose cli)
}
& java @javaOptions -cp $classPath jp.hanaawase.Main $Database $Action @CommandArgs
exit $LASTEXITCODE
