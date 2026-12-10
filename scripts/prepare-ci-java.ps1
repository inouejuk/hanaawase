$ErrorActionPreference = 'Stop'

# Preserve the installed JDK. The hosted runner's native CP1252 cannot represent the CLI fixtures.
$diagnostics = New-Item -ItemType Directory -Force -Path build/ci-diagnostics
$jdk = Join-Path $PWD 'build/ci-java'
if (Test-Path -LiteralPath $jdk) { throw 'The CI Java copy already exists' }
Copy-Item -LiteralPath $env:JAVA_HOME -Destination $jdk -Recurse
$launcher = Join-Path $jdk 'bin/java.exe'
$manifest = Join-Path $diagnostics.FullName 'java.exe.manifest'

$sdk = Join-Path ${env:ProgramFiles(x86)} 'Windows Kits/10/bin'
$manifestTool = Get-ChildItem -LiteralPath $sdk -Directory |
    Where-Object Name -Match '^\d+(\.\d+){3}$' |
    Sort-Object { [version]$_.Name } -Descending |
    ForEach-Object { Join-Path $_.FullName 'x64/mt.exe' } |
    Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
if (!$manifestTool) { throw 'Windows SDK Manifest Tool was not found' }

& $manifestTool -nologo "-inputresource:$launcher;#1" "-out:$manifest"
if ($LASTEXITCODE) { throw 'Could not read the Java launcher manifest' }
$xml = [xml](Get-Content -LiteralPath $manifest -Raw -Encoding UTF8)
$applicationNamespace = 'urn:schemas-microsoft-com:asm.v3'
$encodingNamespace = 'http://schemas.microsoft.com/SMI/2019/WindowsSettings'
$application = $xml.DocumentElement.SelectSingleNode("*[local-name()='application']")
if (!$application) {
    $application = $xml.CreateElement('application', $applicationNamespace)
    [void]$xml.DocumentElement.AppendChild($application)
}
$settings = $application.SelectSingleNode("*[local-name()='windowsSettings']")
if (!$settings) {
    $settings = $xml.CreateElement('windowsSettings', $applicationNamespace)
    [void]$application.AppendChild($settings)
}
$codePage = $settings.SelectSingleNode("*[local-name()='activeCodePage']")
if (!$codePage) {
    $codePage = $xml.CreateElement('activeCodePage', $encodingNamespace)
    [void]$settings.AppendChild($codePage)
}
$codePage.InnerText = 'UTF-8'
$xml.Save($manifest)
& $manifestTool -nologo -manifest $manifest "-outputresource:$launcher;#1"
if ($LASTEXITCODE) { throw 'Could not configure UTF-8 on the CI Java launcher' }

$encoding = (& $launcher -XshowSettings:properties -version 2>&1 | Select-String '^\s+native.encoding\s+=').Line
if ($encoding -notmatch '= UTF-8$') { throw "The CI launcher did not select UTF-8: $encoding" }
$probe = Join-Path $diagnostics.FullName 'CliEncodingProbe.java'
@'
class CliEncodingProbe {
    public static void main(String[] args) {
        if (args.length != 1 || !args[0].equals("\u7a7a\u767d \u5c45\u30e5")) {
            throw new AssertionError("The Java launcher did not preserve the argument");
        }
    }
}
'@ | Set-Content -LiteralPath $probe -Encoding ASCII
& $launcher $probe '空白 居ュ'
if ($LASTEXITCODE) { throw 'Japanese command-line argument round trip failed' }
Write-Output '::notice title=Windows CI Java::UTF-8 native encoding and Japanese argument round trip verified'
"JAVA_HOME=$jdk" | Out-File -FilePath $env:GITHUB_ENV -Encoding utf8 -Append
(Join-Path $jdk 'bin') | Out-File -FilePath $env:GITHUB_PATH -Encoding utf8 -Append
