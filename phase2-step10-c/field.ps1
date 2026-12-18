# Run the copy in kit from the project root in a separate Windows PowerShell process.
param(
    [ValidateSet('Check','Start','Resume','Open','Collect')][string]$Action = 'Check',
    [ValidateSet('PC1','PC2')][string]$PC = 'PC1',
    [ValidateSet('Chrome','Edge')][string]$Browser = 'Chrome',
    [ValidatePattern('^(C[0-9]{2}-[0-9]{2}|S13)(-[A-Za-z0-9]{1,12})?$')][string]$Case = 'C39-01'
)
$ErrorActionPreference = 'Stop'
$root = (Get-Location).Path
$verify = "$root\build\phase2-verification"
$base = "$verify\step10-c"
if ($PSScriptRoot -ne "$base\kit") { throw 'プロジェクト直下から kit 内の field.ps1 を実行してください。' }
$tag = Get-Date -Format 'yyyyMMdd-HHmmss-fff'
$work = "$base\results\$PC\$Browser\$Case"
$trialHome = "$work\home"
$db = "$trialHome\.hanaawase\data\hanaawase.db"
$registry = "$trialHome\.hanaawase\config\database-state.json"
$jar = "$PSScriptRoot\hanaawase-1.0.0.jar"
$java = "$PSScriptRoot\jdk-21.0.13.1+2\bin\java.exe"
$sqlite = "$PSScriptRoot\sqlite3.exe"
$sha = '7a3a9ec79516f6cc3de1c77689928069f9b6e37ec6e3ff0c0a44c35a50f5411b'
$url = 'http://127.0.0.1:8081/startup'

function Test-FieldFile($path, $expected) {
    if ((Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash -ne $expected) { throw "SHA-256 不一致 $path" }
}
function Assert-FieldTarget {
    if (!(Test-Path -LiteralPath $db -PathType Leaf) -or !(Test-Path -LiteralPath $registry -PathType Leaf)) {
        throw '試験DBまたは管理記録がありません。新規作成せず、起動ログと保存先を確認してください。'
    }
    $record = Get-Content -LiteralPath $registry -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($record.state -ne 'READY' -or $record.currentDatabase -ne $db) { throw "READY または試験DBの場所が異なります。期待する場所 $db" }
}
function Get-FieldBrowser($name) {
    $relative = if ($name -eq 'Chrome') { 'Google\Chrome\Application\chrome.exe' } else { 'Microsoft\Edge\Application\msedge.exe' }
    foreach ($dir in @($env:ProgramFiles, [Environment]::GetEnvironmentVariable('ProgramFiles(x86)'), $env:LOCALAPPDATA)) {
        if ($dir -and (Test-Path -LiteralPath "$dir\$relative" -PathType Leaf)) { return Get-Item -LiteralPath "$dir\$relative" }
    }
}
function Assert-FieldPath($path) {
    while ($path -ne $root) {
        if (!$path -or !$path.StartsWith("$root\")) { throw '試験領域外です。' }
        if ((Test-Path -LiteralPath $path) -and ((Get-Item -Force -LiteralPath $path).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw "リンクのため中止 $path" }
        $path = Split-Path -Parent $path
    }
}
Assert-FieldPath $db
Assert-FieldPath $registry
Assert-FieldPath "$verify\runs"
Assert-FieldPath $jar
Test-FieldFile $jar $sha
$exe = Get-FieldBrowser $Browser
if ($Action -eq 'Open') {
    if (!$exe) { throw "$Browser が見つかりません。" }
    Assert-FieldTarget
    $request = [Net.HttpWebRequest]::Create($url)
    $request.Proxy = $null
    $request.AllowAutoRedirect = $false
    $request.Timeout = 15000
    $response = $request.GetResponse()
    try {
        $reader = [IO.StreamReader]::new($response.GetResponseStream(), [Text.Encoding]::UTF8)
        $page = $reader.ReadToEnd()
        $reader.Dispose()
    } finally { $response.Dispose() }
    if (!$page.Contains('data-startup-state="READY"') -or ![Net.WebUtility]::HtmlDecode($page).Contains("<dd>$db</dd>")) {
        throw 'S00で対象DBと利用準備完了を確認できません。起動元を確認してください。'
    }
    $profile = (New-Item -ItemType Directory -Path "$work\profile-$tag").FullName
    "time=$(Get-Date -Format o) $Browser $($exe.VersionInfo.ProductVersion) $profile $url READY $db" |
        Set-Content -LiteralPath "$work\browser-$tag.log" -Encoding UTF8
    Start-Process -FilePath $exe.FullName -ArgumentList @("--user-data-dir=""$profile""",'--no-first-run','--no-default-browser-check','--disable-background-networking','--disable-sync',$url)
    return
}
[void][IO.Directory]::CreateDirectory("$verify\runs")
$guard = [IO.FileStream]::new("$verify\runs\active.lock",[IO.FileMode]::CreateNew,[IO.FileAccess]::ReadWrite,[IO.FileShare]::None,4096,[IO.FileOptions]::DeleteOnClose)
try {
    if ($Action -eq 'Check') {
        $folder = (New-Item -ItemType Directory -Path "$base\results\$PC\check-$tag").FullName
    } else {
        if ($Action -eq 'Start') {
            if (Test-Path -LiteralPath $work) { throw '使用済みです。同一DBなら Resume、別試行はケース末尾に -02 等を追加してください。' }
            if ([Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains 8081) { throw '8081は使用中です。起動元を確認してください。' }
            [void](New-Item -ItemType Directory -Path $trialHome)
            [void](New-Item -ItemType Directory -Path "$work\evidence")
        } else {
            Assert-FieldTarget
        }
        $folder = (New-Item -ItemType Directory -Path "$work\$Action-$tag").FullName
    }
    $env:TEMP = $env:TMP = $env:TMPDIR = [IO.Directory]::CreateDirectory("$folder\tmp").FullName
    [Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
    $manifest = Import-Csv -LiteralPath "$PSScriptRoot\files.csv" -Encoding UTF8
    foreach ($entry in $manifest) {
        if ($Action -eq 'Check' -or $entry.file -in 'sqlite3.exe','jdk-21.0.13.1+2/bin/java.exe','field.ps1') {
            Test-FieldFile "$PSScriptRoot\$($entry.file)" $entry.sha256
        }
    }
    $meta = "$folder\run.log"
    "time=$(Get-Date -Format o) action=$Action pc=$PC jar=$sha folder=$folder" | Tee-Object -FilePath $meta
    if ($Action -eq 'Check') {
        $dummyHome = [IO.Directory]::CreateDirectory("$folder\home").FullName
        $version = & $java "-Duser.home=$dummyHome" "-Djava.io.tmpdir=$env:TEMP" --version
        if ($LASTEXITCODE -or $version[0] -notmatch '21\.0\.13\.1') { throw '同梱Java 21を確認してください。' }
        $sqliteVersion = & $sqlite -version
        if ($LASTEXITCODE) { throw 'SQLite CLI を確認してください。' }
        & {
            "SHA-256 OK files=$($manifest.Count)"
            $version
            "SQLite $sqliteVersion"
            foreach ($name in 'Chrome','Edge') {
                $found = Get-FieldBrowser $name
                if ($found) { "$name $($found.VersionInfo.ProductVersion)" } else { "$name 未検出。このブラウザの試験は保留。" }
            }
            $drive = [IO.DriveInfo]::new([IO.Path]::GetPathRoot($root))
            "drive=$($drive.DriveFormat) freeBytes=$($drive.AvailableFreeSpace) OS=$([Environment]::OSVersion.Version)"
            "winver と実機の画面・搭載機器を環境票に記入してください。"
        } | Tee-Object -FilePath $meta -Append
        return
    }
    "browser=$Browser $($exe.VersionInfo.ProductVersion) case=$Case home=$trialHome DB=$db" | Tee-Object -FilePath $meta -Append
    if ($Action -eq 'Collect') {
        foreach ($file in @("$trialHome\.hanaawase-lifecycle.lock","$db.lock",$db,$registry)) {
            $handle = [IO.File]::Open($file,'Open','Read','None')
            $handle.Dispose()
        }
        foreach ($side in '-journal','-wal','-shm') {
            if (Test-Path -LiteralPath "$db$side") { throw "副ファイルをそのまま保全してください $db$side" }
        }
        $hash = (Get-FileHash -LiteralPath $db).Hash
        $copy = "$folder\snapshot.db"
        [IO.File]::Copy($db,$copy,$false)
        Test-FieldFile $copy $hash
        $check = & $sqlite -init NUL -batch -bail -readonly $copy 'PRAGMA user_version; PRAGMA integrity_check; SELECT COUNT(*) FROM sqlite_schema WHERE type=''table''; PRAGMA foreign_key_check;'
        if ($LASTEXITCODE -or ($check -join ',') -ne '1,ok,8') { throw 'DBの検査不一致。証拠を保全し、この試験を中止してください。' }
        foreach ($table in 'sqlite_schema','cards','players','games','game_players','rounds','round_results','captured_cards','round_yaku_results') {
            $order = switch ($table) {
                'sqlite_schema' {'1,2'}
                'game_players' {'1,2'}
                'rounds' {'1,2'}
                'round_results' {'1,2,3'}
                'captured_cards' {'1,2,3,4'}
                'round_yaku_results' {'1,2,3,4'}
                default {'1'}
            }
            $out = "$folder\$table.json"
            & $sqlite -init NUL -batch -bail -readonly -json $copy "SELECT * FROM $table ORDER BY $order;" | Set-Content -LiteralPath $out -Encoding UTF8
            if ($LASTEXITCODE) { throw "読取り失敗 $table" }
            if (!(Test-Path -LiteralPath $out) -or (Get-Item -LiteralPath $out).Length -le 3) { '[]' | Set-Content -LiteralPath $out -Encoding UTF8 }
        }
        Test-FieldFile $copy $hash
        Test-FieldFile $db $hash
        Get-ChildItem -LiteralPath $folder -File -Filter '*.json' | Get-FileHash | Select-Object Hash,Path |
            Export-Csv -LiteralPath "$folder\logical.csv" -NoTypeInformation -Encoding UTF8
        "snapshot=$hash registry=$((Get-FileHash -LiteralPath $registry).Hash) exclusiveRead=OK sidecars=0 version=1 tables=8 integrity=ok fk=0" |
            Tee-Object -FilePath $meta -Append
        return
    }
    if ($Action -eq 'Start') {
        $seed = switch -Regex ($Case) {
            '^S13(-|$)' {'Q100.db'}
            '^C42-01(-|$)' {'updated.db'}
            '^C47-09(-|$)' {'restored.db'}
        }
        if ($seed) {
            $item = $manifest | Where-Object file -eq "fixtures/$seed"
            $src = "$PSScriptRoot\fixtures\$seed"
            Test-FieldFile $src $item.sha256
            [void][IO.Directory]::CreateDirectory((Split-Path -Parent $db))
            [IO.File]::Copy($src,$db,$false)
            Test-FieldFile $db $item.sha256
            "input=$seed sha256=$($item.sha256)" | Tee-Object -FilePath $meta -Append
        }
    }
    # Use only the packaged Spring configuration, no database or recovery option.
    foreach ($key in @(Get-ChildItem Env: | Where-Object Name -Match '^(SPRING_|HANAAWASE_|SERVER_|LOGGING_|JAVA_TOOL_OPTIONS$|_JAVA_OPTIONS$|JDK_JAVA_OPTIONS$)')) {
        [Environment]::SetEnvironmentVariable($key.Name,$null,'Process')
    }
    "URL=$url  別のPowerShellで Open を実行してください。終了はこの画面で Ctrl+C。" | Tee-Object -FilePath $meta -Append
    Push-Location -LiteralPath $folder
    try {
        $jvm = @("-Duser.home=$trialHome","-Djava.io.tmpdir=$env:TEMP","-Dorg.sqlite.tmpdir=$env:TEMP",'-Dfile.encoding=UTF-8')
        & $java @jvm -jar $jar --server.port=8081 "--server.tomcat.basedir=$folder\tomcat" "--logging.file.name=$folder\server.log"
        if ($LASTEXITCODE -notin 0,130) { throw "Java終了コード $LASTEXITCODE" }
    } finally { Pop-Location }
} finally { $guard.Dispose() }
