# Give the packaged JVM a private console so Ctrl+C cannot affect the runner or the user.
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$logPath = $args[0]
$javaPath = $args[1]
$javaArgs = $args[2..($args.Count - 1)]
$stopInput = [Console]::In
Add-Type @'
using System;
using System.Runtime.InteropServices;
public static class VerificationConsole {
    [DllImport("kernel32.dll")] public static extern bool FreeConsole();
    [DllImport("kernel32.dll", SetLastError=true)] public static extern bool AllocConsole();
    [DllImport("kernel32.dll", SetLastError=true)] public static extern bool GenerateConsoleCtrlEvent(uint signal, uint group);
    [DllImport("kernel32.dll", SetLastError=true)] public static extern bool SetConsoleCtrlHandler(IntPtr handler, bool add);
    [DllImport("kernel32.dll")] public static extern IntPtr GetConsoleWindow();
    [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr window, int command);
}
'@
[void][VerificationConsole]::FreeConsole()
if (-not [VerificationConsole]::AllocConsole()) { throw 'Could not allocate the private test console.' }
[void][VerificationConsole]::ShowWindow([VerificationConsole]::GetConsoleWindow(), 0)

$startup = New-Object System.Diagnostics.ProcessStartInfo
$startup.FileName = $javaPath
$startup.Arguments = ($javaArgs | ForEach-Object { '"' + $_ + '"' }) -join ' '
$startup.UseShellExecute = $false
$startup.RedirectStandardOutput = $true
$startup.RedirectStandardError = $true
# Some launchers ignore Ctrl+C. Clear that inheritable flag in this private
# console before starting Java, then protect only the controller below.
if (-not [VerificationConsole]::SetConsoleCtrlHandler([IntPtr]::Zero, $false)) { throw 'Could not enable Ctrl+C for the test JVM.' }
$child = $out = $err = $null
try {
    $out = [System.IO.FileStream]::new($logPath, 'Create', 'Write', 'ReadWrite', 1)
    $err = [System.IO.FileStream]::new($logPath + '.stderr', 'Create', 'Write', 'ReadWrite', 1)
    $child = [System.Diagnostics.Process]::Start($startup)
    $copyOut = $child.StandardOutput.BaseStream.CopyToAsync($out)
    $copyErr = $child.StandardError.BaseStream.CopyToAsync($err)
    if (-not [VerificationConsole]::SetConsoleCtrlHandler([IntPtr]::Zero, $true)) { throw 'Could not protect the test controller from Ctrl+C.' }
    if ($stopInput.ReadLine() -ne 'stop') { throw 'The test controller stopped unexpectedly.' }
    if (-not [VerificationConsole]::GenerateConsoleCtrlEvent(0, 0)) { throw 'Could not deliver Ctrl+C to the test JVM.' }
    if (-not $child.WaitForExit(20000)) { throw 'The test JVM did not respond to Ctrl+C.' }
    [void]$copyOut.GetAwaiter().GetResult()
    [void]$copyErr.GetAwaiter().GetResult()
    exit $child.ExitCode
} finally {
    if ($child -and -not $child.HasExited) { $child.Kill(); $child.WaitForExit() }
    if ($out) { $out.Dispose() }
    if ($err) { $err.Dispose() }
    if ($child) { $child.Dispose() }
}
