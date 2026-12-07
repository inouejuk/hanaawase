# Shared development-only JVM options. Does not change environment variables.
function Get-HanaDevelopmentJavaOptions {
    param(
        [Parameter(Mandatory=$true)][ValidateSet('phase1','cli','web')][string]$Purpose,
        [switch]$IsolatedUserHome
    )
    $developmentTemp = Join-Path $PSScriptRoot ('build/tmp/' + $Purpose)
    New-Item -ItemType Directory -Force -Path $developmentTemp | Out-Null
    Write-Output ('-Djava.io.tmpdir=' + $developmentTemp)
    Write-Output ('-Dorg.sqlite.tmpdir=' + $developmentTemp)
    if ($IsolatedUserHome) {
        $verificationHome = Join-Path $PSScriptRoot 'build/phase2-verification/phase1-user-home'
        New-Item -ItemType Directory -Force -Path $verificationHome | Out-Null
        Write-Output ('-Duser.home=' + $verificationHome)
    }
}
