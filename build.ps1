<#
  Lumaia Remote – egykattintásos Windows build
  ============================================
  Futtatás: dupla katt a build.bat-ra, vagy PowerShellben:  .\build.ps1
  Kapcsolók:
    -SkipTests   tesztek kihagyása (gyorsabb)
    -AllAbis     univerzális APK (emulátor / 32 bites telefon); alapból csak arm64 (Galaxy S21 FE)
    -NoObs       OBS modul nélküli build (minden más ugyanúgy működik)
    -Install     a kész APK-k telepítése USB-n csatlakoztatott telefonra (adb, USB-hibakeresés kell)
    -Yes         minden kérdésre automatikusan igen (JDK / Android SDK letöltés)
  Az első build internetet igényel (Gradle, függőségek, Android SDK). Az alkalmazás futás közben
  NEM igényel internetet.
#>
param([switch]$SkipTests, [switch]$AllAbis, [switch]$NoObs, [switch]$Install, [switch]$Yes)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
Set-Location -LiteralPath $PSScriptRoot

function Step([string]$m) { Write-Host "`n==> $m" -ForegroundColor Cyan }
function Ok([string]$m) { Write-Host "    OK  $m" -ForegroundColor Green }
function Warn([string]$m) { Write-Host "    !   $m" -ForegroundColor Yellow }
function Fail([string]$m) { Write-Host "`nHIBA: $m" -ForegroundColor Red; exit 1 }
function Ask([string]$q) {
    if ($Yes) { return $true }
    $a = Read-Host "$q [i/n]"
    return $a -match '^(i|igen|y|yes)$'
}

$sdkCmdlineUrl = 'https://dl.google.com/android/repository/commandlinetools-win-13114758_latest.zip'
$sdkPackages = @('platform-tools', 'platforms;android-36', 'build-tools;35.0.0')

# ---------------------------------------------------------------- 1. Java
Step 'Java (JDK 17 vagy újabb) keresése'
function Get-JavaMajor([string]$javaExe) {
    # java -version writes to stderr; in Windows PowerShell 5.1 that becomes an error record, so
    # do not let 'Stop' turn it into an exception here.
    $ErrorActionPreference = 'Continue'
    try {
        $out = (& $javaExe -version 2>&1 | Out-String)
        if ($out -match 'version "(\d+)(\.(\d+))?') {
            $major = [int]$Matches[1]
            if ($major -eq 1 -and $Matches[3]) { $major = [int]$Matches[3] }
            return $major
        }
    } catch { }
    return 0
}
$javaCandidates = @()
if ($env:JAVA_HOME) { $javaCandidates += (Join-Path $env:JAVA_HOME 'bin\java.exe') }
$javaCandidates += @(
    "$env:ProgramFiles\Android\Android Studio\jbr\bin\java.exe",
    "$env:LOCALAPPDATA\Programs\Android Studio\jbr\bin\java.exe"
)
$inPath = Get-Command java.exe -ErrorAction SilentlyContinue
if ($inPath) { $javaCandidates += $inPath.Source }
$javaExe = $null
foreach ($c in $javaCandidates) {
    if ($c -and (Test-Path -LiteralPath $c) -and (Get-JavaMajor $c) -ge 17) { $javaExe = $c; break }
}
if (-not $javaExe) {
    Warn 'Nem található JDK 17+.'
    $winget = Get-Command winget.exe -ErrorAction SilentlyContinue
    if ($winget -and (Ask 'Telepítsem a Microsoft OpenJDK 21-et winget-tel?')) {
        & winget install --id Microsoft.OpenJDK.21 -e --accept-package-agreements --accept-source-agreements
        $jdk = Get-ChildItem "$env:ProgramFiles\Microsoft" -Directory -Filter 'jdk-21*' -ErrorAction SilentlyContinue | Sort-Object Name -Descending | Select-Object -First 1
        if ($jdk) { $javaExe = Join-Path $jdk.FullName 'bin\java.exe' }
    }
    if (-not $javaExe) { Fail 'Telepíts JDK 17-et vagy újabbat (pl. Android Studio, vagy: winget install Microsoft.OpenJDK.21), majd futtasd újra.' }
}
$env:JAVA_HOME = Split-Path (Split-Path $javaExe -Parent) -Parent
Ok "Java $(Get-JavaMajor $javaExe): $env:JAVA_HOME"

# ---------------------------------------------------------------- 2. Android SDK
Step 'Android SDK keresése'
$sdk = $null
foreach ($c in @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, "$env:LOCALAPPDATA\Android\Sdk")) {
    if (-not $c) { continue }
    if ((Test-Path -LiteralPath (Join-Path $c 'platform-tools')) -or (Test-Path -LiteralPath (Join-Path $c 'cmdline-tools'))) { $sdk = $c; break }
}
if (-not $sdk) {
    $sdk = "$env:LOCALAPPDATA\Android\Sdk"
    Warn "Nincs Android SDK. Cél: $sdk"
    if (-not (Ask 'Letöltsem az Android command-line tools-t és a szükséges SDK csomagokat (~1 GB)?')) {
        Fail 'Telepítsd az Android Studiót (vagy az Android SDK-t), majd futtasd újra.'
    }
    $tmp = Join-Path $env:TEMP 'lumaia-cmdline-tools.zip'
    Invoke-WebRequest -Uri $sdkCmdlineUrl -OutFile $tmp -UseBasicParsing
    $extract = Join-Path $env:TEMP 'lumaia-cmdline-tools'
    if (Test-Path $extract) { Remove-Item $extract -Recurse -Force }
    Expand-Archive -LiteralPath $tmp -DestinationPath $extract
    $dest = Join-Path $sdk 'cmdline-tools\latest'
    New-Item -ItemType Directory -Force -Path $dest | Out-Null
    Copy-Item -Path (Join-Path $extract 'cmdline-tools\*') -Destination $dest -Recurse -Force
}
$env:ANDROID_HOME = $sdk
$sdkmanager = Get-ChildItem -Path (Join-Path $sdk 'cmdline-tools') -Recurse -Filter 'sdkmanager.bat' -ErrorAction SilentlyContinue | Select-Object -First 1
$needPkgs = -not (Test-Path (Join-Path $sdk 'platforms\android-36')) -or -not (Test-Path (Join-Path $sdk 'build-tools\35.0.0'))
if ($sdkmanager -and $needPkgs) {
    Step 'SDK licencek elfogadása és csomagok telepítése'
    $yes = ('y' + [Environment]::NewLine) * 30
    $yes | & $sdkmanager.FullName --sdk_root="$sdk" --licenses | Out-Null
    & $sdkmanager.FullName --sdk_root="$sdk" @sdkPackages
    if ($LASTEXITCODE -ne 0) { Fail 'Az SDK csomagok telepítése nem sikerült.' }
} elseif ($needPkgs) {
    Warn 'Nincs sdkmanager: a Gradle megpróbálja letölteni a hiányzó csomagokat (elfogadott licenc kell, pl. Android Studio SDK Managerben).'
}
# local.properties (Java properties formátum: \ és : escape)
$escaped = $sdk.Replace('\', '\\').Replace(':', '\:')
Set-Content -LiteralPath 'local.properties' -Value "sdk.dir=$escaped" -Encoding ASCII
Ok "Android SDK: $sdk"

# ---------------------------------------------------------------- 3. Build + tesztek
$props = @('--no-daemon', '--console=plain')
if ($AllAbis) { $props += '-Plumaia.allAbis=true' }
if ($NoObs) { $props += '-Plumaia.withObs=false' }
$tasks = @()
if (-not $SkipTests) { $tasks += @(':core:test', ':remote:test', ':obs:test', ':streaming:testDebugUnitTest') }
$tasks += @(':app:assembleDebug', ':diagnostics:assembleDebug')

if (-not (Test-Path -LiteralPath 'signing\lumaia.keystore')) {
    Warn 'Nincs signing\lumaia.keystore: az APK más kulccsal készül, ezért a telefonon lévő verzióra nem települ frissítésként (lásd signing\README.md).'
}

Step ("Gradle: " + ($tasks -join ' '))
& .\gradlew.bat @props @tasks
if ($LASTEXITCODE -ne 0) { Fail 'A Gradle build vagy egy teszt hibával állt le (lásd fent). A teszt-riportok: <modul>\build\reports\tests\' }
Ok 'Build és tesztek rendben'

$node = Get-Command node.exe -ErrorAction SilentlyContinue
if ($node -and -not $SkipTests) {
    Step 'Webes unit tesztek (Node.js)'
    & node --test tools/webtest/unit.test.mjs
    if ($LASTEXITCODE -ne 0) { Fail 'A webes unit tesztek hibásak.' }
    Ok 'Webes tesztek rendben'
}

# ---------------------------------------------------------------- 4. dist\
Step 'APK-k másolása a dist\ mappába'
New-Item -ItemType Directory -Force -Path 'dist' | Out-Null
# a fájlnév a verziót is tartalmazza, pl. Lumaia-Remote-v1.1.0.apk
function Get-VersionName([string]$gradleFile) {
    $m = Select-String -LiteralPath $gradleFile -Pattern '^\s*versionName\s*=\s*"([^"]+)"' | Select-Object -First 1
    if (-not $m) { Fail "Nincs versionName: $gradleFile" }
    return $m.Matches[0].Groups[1].Value
}
$apps = @(
    @{ src = 'app\build\outputs\apk\debug\app-debug.apk'; dst = "dist\Lumaia-Remote-v$(Get-VersionName 'app\build.gradle.kts').apk" },
    @{ src = 'diagnostics\build\outputs\apk\debug\diagnostics-debug.apk'; dst = "dist\Lumaia-Diagnostics-v$(Get-VersionName 'diagnostics\build.gradle.kts').apk" }
)
foreach ($a in $apps) {
    if (-not (Test-Path -LiteralPath $a.src)) { Fail "Hiányzik: $($a.src)" }
    Copy-Item -LiteralPath $a.src -Destination $a.dst -Force
    $h = (Get-FileHash -LiteralPath $a.dst -Algorithm SHA256).Hash.ToLower()
    $mb = [math]::Round((Get-Item -LiteralPath $a.dst).Length / 1MB, 1)
    Ok "$($a.dst)  ($mb MB)  sha256 $h"
}

# ---------------------------------------------------------------- 5. telepítés (opcionális)
if ($Install) {
    Step 'Telepítés USB-n (adb)'
    $adb = Join-Path $sdk 'platform-tools\adb.exe'
    if (-not (Test-Path -LiteralPath $adb)) { Fail 'Nincs adb.exe (platform-tools).' }
    & $adb devices
    foreach ($a in $apps) { & $adb install -r $a.dst; if ($LASTEXITCODE -ne 0) { Fail "Telepítés sikertelen: $($a.dst)" } }
    Ok 'Telepítve'
}

Write-Host "`nKész. Következő lépés: docs\TELEPITES.md" -ForegroundColor Green
