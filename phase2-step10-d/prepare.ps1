# Rebuild the field kit from the frozen, blank STEP10-D packet. Never copy results.
param(
    [Parameter(Mandatory)][ValidatePattern('^\d{8}-\d{4}$')][string]$RunId,
    [string]$SourceKit = '.\build\phase2-verification\step10-d\20261224-0645\packet\kit'
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$root = Split-Path -Parent $PSScriptRoot
$source = (Resolve-Path -LiteralPath $SourceKit).Path
$relative = "build/phase2-verification/step10-d/$RunId/packet"
$packet = "$root\$relative"
$kit = "$packet\kit"
$jar = 'hanaawase-1.0.0.jar'
$jarHash = 'c8f62a5dd9c52302585186b1396763045038fe34d2be6b5bcb14a78414d49449'
$original = '699e453e6df8470c95e1681ebedf013fdfa6c218d989d026801d920b34d09644'
$zipName = "step10-d-$RunId-windows.zip"
$utf8 = [Text.UTF8Encoding]::new($false)
function Get-FieldHash($file) { (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant() }
function Assert-FieldHash($file,$sha) {
    if ((Get-FieldHash $file) -ne $sha) { throw "SHA-256 mismatch: $file" }
}
function Get-StreamHash($entry) {
    $stream = $entry.Open()
    try { (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash.ToLowerInvariant() }
    finally { $stream.Dispose() }
}
if ($RunId -eq '20261224-0645' -or (Test-Path -LiteralPath $packet)) { throw "Keep existing packet: $packet" }
Assert-FieldHash "$source\files.csv" $original
$inputFiles = Import-Csv -LiteralPath "$source\files.csv" -Encoding UTF8
if ($inputFiles.Count -ne 553) { throw 'Wrong baseline size' }
foreach ($row in $inputFiles) { Assert-FieldHash "$source\$($row.file)" $row.sha256 }
Assert-FieldHash "$source\$jar" $jarHash
"$(Get-Date -Format o) baseline=$original verified=$($inputFiles.Count) jar=$jarHash"

[void](New-Item -ItemType Directory -Path $packet)
$stage = (New-Item -ItemType Directory -Path "$packet\prepare").FullName
$env:TEMP = $env:TMP = $env:TMPDIR = [IO.Directory]::CreateDirectory("$stage\tmp").FullName
foreach ($key in 'JAVA_TOOL_OPTIONS','_JAVA_OPTIONS','JDK_JAVA_OPTIONS') {
    [Environment]::SetEnvironmentVariable($key,$null,'Process')
}
$hashes = @{}
foreach ($row in $inputFiles) {
    $name = $row.file
    if ($name -in 'sqlite3.exe','field.ps1','book.html','guide.html') { continue }
    $target = "$kit\$name"
    [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($target))
    [IO.File]::Copy("$source\$name",$target,$false)
    Assert-FieldHash $target $row.sha256
    $hashes[$name] = $row.sha256
}
# Reuse exactly the two libraries shipped in the candidate, without touching the executable JAR.
$lib = [IO.Directory]::CreateDirectory("$kit\verify").FullName
$libraries = @('sqlite-jdbc-3.50.3.0.jar','jackson-core-2.21.4.jar')
$archive = [IO.Compression.ZipFile]::OpenRead("$kit\$jar")
try {
    foreach ($name in $libraries) {
        $entry = $archive.GetEntry("BOOT-INF/lib/$name")
        [IO.Compression.ZipFileExtensions]::ExtractToFile($entry,"$lib\$name",$false)
        $hashes["verify/$name"] = Get-StreamHash $entry
        Assert-FieldHash "$lib\$name" $hashes["verify/$name"]
    }
    $images = Import-Csv -LiteralPath "$kit\images.csv" -Encoding UTF8
    if ($images.Count -ne 48) { throw 'Expected 48 images' }
    foreach ($image in $images) {
        $entry = $archive.GetEntry($image.jarEntry)
        if ($entry.Length -ne [long]$image.bytes -or (Get-StreamHash $entry) -ne $image.sha256) { throw $image.png }
        Assert-FieldHash "$kit\cards\$($image.png)" $image.sha256
        Assert-FieldHash "$root\img\cards\$($image.png)" $image.sha256
    }
} finally { $archive.Dispose() }
$jdk = "$kit\jdk-21.0.13.1+2\bin"
$cp = "$lib;$lib\$($libraries[0]);$lib\$($libraries[1])"
& "$jdk\javac.exe" "-J-Duser.home=$stage" "-J-Djava.io.tmpdir=$env:TEMP" -encoding UTF-8 -cp $cp -d $lib "$PSScriptRoot\FieldDatabase.java"
if ($LASTEXITCODE) { throw 'FieldDatabase compilation failed' }
$hashes['verify/FieldDatabase.class'] = Get-FieldHash "$lib\FieldDatabase.class"
$fixtures = @{ 'Q100.db'=1200; 'updated.db'=1; 'restored.db'=3 }
foreach ($name in $fixtures.Keys) {
    $folder = (New-Item -ItemType Directory -Path "$stage\$name-check").FullName
    $copy = "$folder\snapshot.db"
    [IO.File]::Copy("$kit\fixtures\$name",$copy,$false)
    Assert-FieldHash $copy $hashes["fixtures/$name"]
    & "$jdk\java.exe" "-Duser.home=$stage" "-Djava.io.tmpdir=$folder" "-Dorg.sqlite.tmpdir=$folder" -cp $cp FieldDatabase $copy $fixtures[$name]
    if ($LASTEXITCODE) { throw "Fixture validation failed: $name" }
    Assert-FieldHash $copy $hashes["fixtures/$name"]
    "fixture=$name rounds=$($fixtures[$name]) integrity=ok fk=0"
}
$forms = @(Get-ChildItem "$kit\forms" -File -Filter '*.csv')
$runs = Import-Csv "$kit\forms\runs.csv" -Encoding UTF8
if ($forms.Count -ne 8 -or $runs.Count -ne 579) { throw 'Unexpected form count' }
"forms=$($forms.Count) runs=$($runs.Count) images=$($images.Count)"

# Only the frozen blank form and guide are inputs. Keep their embedded data and JSON format.
$count = $hashes.Count + 3
$book = [IO.File]::ReadAllText("$source\book.html").Replace('20261224-0645',$RunId)
if (!$book.Contains($jarHash)) { throw 'Wrong book candidate' }
$book = $book.Replace('花札　/　STEP10-D</span>',"花札　/　STEP10-D　$RunId</span>")
[IO.File]::WriteAllText("$kit\book.html",$book,$utf8)
$guide = [IO.File]::ReadAllText("$source\guide.html").Replace('20261224-0645',$RunId)
$guide = $guide.Replace('step10-d-windows.zip',$zipName).Replace('同梱物553件',"同梱物$count 件")
$guide = $guide.Replace('STEP10-D 候補版',"STEP10-D 候補版　$RunId")
$guide = $guide.Replace('例は同じ絶対パスです。','PC2では未使用の場所（例 C:\project\hanaawase_test4）を選びます。')
$guide = $guide.Replace('powershell.exe -NoProfile -File','powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File')
$guide = $guide.Replace('<h3 id="shell">',@"
<p>ZIP は展開前に配布側の SHA-256 と照合します。Java 21 と候補 JAR の SQLite JDBC を使います。Check で SQLite 3.50.3、JDBC=3.50.3.0、native=true を確認します。Collect は停止後の専用コピーを読み取り、同じ内容をメモリ上でも検査します。</p>
<p>RemoteSigned はこのコマンドの PowerShell だけに適用します。実行ポリシーやアプリ制御で拒否された場合はその画面と時刻を記録し、中止してください。設定変更・ブロック解除は行いません。</p>
<h3 id="shell">
"@)
if (!$guide.Contains("同梱物$count 件") -or !$guide.Contains($zipName) -or !$guide.Contains('native=true')) { throw 'Guide mismatch' }
[IO.File]::WriteAllText("$kit\guide.html",$guide,$utf8)
$hashes['guide.html'] = Get-FieldHash "$kit\guide.html"
$hashes['book.html'] = Get-FieldHash "$kit\book.html"

$lines = @('file,sha256') + @($hashes.Keys | Sort-Object | ForEach-Object { "$_,$($hashes[$_])" })
$sha = [Security.Cryptography.SHA256]::Create()
try { $listHash = [BitConverter]::ToString($sha.ComputeHash($utf8.GetBytes(($lines -join "`n")))).Replace('-','') }
finally { $sha.Dispose() }
$field = [IO.File]::ReadAllText("$PSScriptRoot\field.ps1").Replace('@RUN@',$RunId).Replace('@JAR_SHA@',$jarHash)
$field = $field.Replace('@COUNT@',"$count").Replace('@LIST_SHA@',$listHash)
[IO.File]::WriteAllText("$kit\field.ps1",$field,[Text.UTF8Encoding]::new($true))
$hashes['field.ps1'] = Get-FieldHash "$kit\field.ps1"
$lines += "field.ps1,$($hashes['field.ps1'])"
[IO.File]::WriteAllLines("$kit\files.csv",[string[]]$lines,[Text.UTF8Encoding]::new($true))
$hashes['files.csv'] = Get-FieldHash "$kit\files.csv"
if ($hashes.Count -ne $count+1 -or @(Get-ChildItem -LiteralPath $kit -Recurse -Force -File).Count -ne $hashes.Count) {
    throw 'Unexpected kit contents'
}
$zipPath = "$packet\$zipName"
$zip = [IO.Compression.ZipFile]::Open($zipPath,'Create')
try {
    foreach ($name in ($hashes.Keys | Sort-Object)) {
        Assert-FieldHash "$kit\$name" $hashes[$name]
        [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,"$kit\$name","$relative/kit/$name",'Fastest')
    }
} finally { $zip.Dispose() }
$zip = [IO.Compression.ZipFile]::OpenRead($zipPath)
try {
    if ($zip.Entries.Count -ne $hashes.Count) { throw 'ZIP entry count' }
    foreach ($name in $hashes.Keys) {
        if ((Get-StreamHash $zip.GetEntry("$relative/kit/$name")) -ne $hashes[$name]) { throw "ZIP mismatch: $name" }
    }
} finally { $zip.Dispose() }
$zipHash = Get-FieldHash $zipPath
"$zipHash  $zipName" | Set-Content -LiteralPath "$zipPath.sha256" -Encoding ASCII
"$(Get-Date -Format o) files=$count manifest=$($hashes['files.csv']) zipEntries=$($hashes.Count) zip=$zipHash"
