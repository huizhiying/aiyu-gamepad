# 爱语陪玩手柄 - 纯命令行构建脚本（aapt2 + javac + d8 + zipalign + apksigner，无需 Gradle）
$ErrorActionPreference = 'Stop'

$root       = Split-Path -Parent $MyInvocation.MyCommand.Path
$sdk        = 'D:\AI\android-sdk'
$bt         = Join-Path $sdk 'build-tools\android-14'
$aapt2      = Join-Path $bt 'aapt2.exe'
$zipalign   = Join-Path $bt 'zipalign.exe'
$d8jar      = Join-Path $bt 'lib\d8.jar'
$apksigner  = Join-Path $bt 'lib\apksigner.jar'
$androidJar = Join-Path $sdk 'platform-34\android-34\android.jar'
$jdk        = 'C:\Program Files\Java\jdk-17\bin'
$javac      = Join-Path $jdk 'javac.exe'
$java       = Join-Path $jdk 'java.exe'
$keytool    = Join-Path $jdk 'keytool.exe'

$versionName = '1.5.14'
$build   = Join-Path $root 'build'
$outDir  = Join-Path $root 'output'
$genDir  = Join-Path $build 'gen'
$clsDir  = Join-Path $build 'classes'
$dexDir  = Join-Path $build 'dex'
$ksDir   = Join-Path $root 'keystore'
$ksPath  = Join-Path $ksDir 'aiyu-gamepad.jks'

foreach ($d in @($build, $outDir, $ksDir)) { New-Item -ItemType Directory -Force -Path $d | Out-Null }
foreach ($d in @($genDir, $clsDir, $dexDir)) { if (Test-Path $d) { Remove-Item -Recurse -Force $d }; New-Item -ItemType Directory -Force -Path $d | Out-Null }

Write-Host '[1/7] aapt2 compile ...'
& $aapt2 compile --dir (Join-Path $root 'res') -o (Join-Path $build 'res.zip')
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }

Write-Host '[2/7] aapt2 link ...'
& $aapt2 link -o (Join-Path $build 'base.apk') -I $androidJar `
    --manifest (Join-Path $root 'AndroidManifest.xml') `
    --java $genDir --min-sdk-version 30 --target-sdk-version 34 `
    (Join-Path $build 'res.zip')
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

Write-Host '[3/7] javac ...'
$sources = @()
$sources += Get-ChildItem (Join-Path $root 'src') -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$sources += Get-ChildItem $genDir -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$srcList = Join-Path $build 'sources.txt'
Set-Content -Path $srcList -Value ($sources | ForEach-Object { '"' + ($_ -replace '\\','/') + '"' }) -Encoding UTF8
& $javac "@$srcList" -encoding UTF-8 -source 8 -target 8 -nowarn -classpath $androidJar -d $clsDir
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }

Write-Host '[4/7] d8 ...'
$classFiles = Get-ChildItem $clsDir -Recurse -Filter *.class | ForEach-Object { $_.FullName }
& $java -cp $d8jar com.android.tools.r8.D8 --release --min-api 30 --lib $androidJar --output $dexDir @classFiles
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }
if (-not (Test-Path (Join-Path $dexDir 'classes.dex'))) { throw 'classes.dex not generated' }

Write-Host '[5/7] package classes.dex into apk ...'
$unsigned = Join-Path $build 'unsigned.apk'
Copy-Item -Force (Join-Path $build 'base.apk') $unsigned
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($unsigned, 'Update')
try {
    $dexEntry = $zip.GetEntry('classes.dex')
    if ($dexEntry) { $dexEntry.Delete() }
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, (Join-Path $dexDir 'classes.dex'), 'classes.dex', [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    $manualEntry = $zip.GetEntry('assets/manual.md')
    if ($manualEntry) { $manualEntry.Delete() }
    $manualSrc = Join-Path $root '使用说明.md'
    if (Test-Path $manualSrc) {
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $manualSrc, 'assets/manual.md', [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    } else {
        throw '使用说明.md not found (needed as assets/manual.md)'
    }
} finally { $zip.Dispose() }

Write-Host '[6/7] zipalign + sign ...'
if (-not (Test-Path $ksPath)) {
    & $keytool -genkeypair -keystore $ksPath -alias gamepad -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass android -keypass android -dname 'CN=AiyuGamePad, OU=Huiying, O=Huiying, C=CN'
    if ($LASTEXITCODE -ne 0) { throw 'keytool failed' }
}
$aligned = Join-Path $build 'aligned.apk'
& $zipalign -f 4 $unsigned $aligned
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }
$finalAscii = Join-Path $outDir 'AiyuGamePad-v1.5.14.apk'
& $java -jar $apksigner sign --ks $ksPath --ks-key-alias gamepad --ks-pass pass:android --key-pass pass:android --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out $finalAscii $aligned
if ($LASTEXITCODE -ne 0) { throw 'apksigner sign failed' }

Write-Host '[7/7] verify ...'
& $java -jar $apksigner verify --verbose $finalAscii
if ($LASTEXITCODE -ne 0) { throw 'apksigner verify failed' }
& $aapt2 dump badging $finalAscii | Select-String -Pattern '^(package|sdkVersion|targetSdkVersion|application-label|launchable-activity|uses-permission)' | ForEach-Object { Write-Host $_.Line }

$finalCn = Join-Path $outDir '爱语陪玩手柄-v1.5.14.apk'
Copy-Item -Force $finalAscii $finalCn
Write-Host "OK -> $finalCn"
Get-Item $finalCn | Select-Object FullName, @{n='SizeKB';e={[math]::Round($_.Length/1KB,1)}}