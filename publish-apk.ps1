# publish-apk.ps1
# Uploads your newest built Extreme IPTV APK to the ExtremeIPTV-APK GitHub repo,
# so the download link always gives the latest version.
#
# Before running: build the APK in Android Studio
#   (Build > Generate Signed App Bundle / APK > APK > release).
#
# Run from PowerShell:  .\publish-apk.ps1
# Optional:             .\publish-apk.ps1 -Apk "D:\somewhere\ExtremeIPTV-release.apk"

param(
    [string]$ProjectDir = "$env:USERPROFILE\AndroidStudioProjects\ExtremeIPTV",
    [string]$Apk = "",
    [string]$RepoUrl = "https://github.com/mtwarren1207/ExtremeIPTV-APK.git",
    [string]$RepoDir = "$env:USERPROFILE\ExtremeIPTV-APK"
)

$ErrorActionPreference = "Stop"

if (-not (Get-Command git -ErrorAction SilentlyContinue)) {
    Write-Host "Git is not installed. Install Git for Windows from git-scm.com, then run this again." -ForegroundColor Red
    exit 1
}

# 1. Find the APK to publish
if ($Apk -eq "") {
    $Apk = Join-Path $ProjectDir "app\release\ExtremeIPTV-release.apk"
}
if (-not (Test-Path $Apk)) {
    Write-Host "APK not found: $Apk" -ForegroundColor Red
    Write-Host "Build it in Android Studio first, or pass its location with -Apk." -ForegroundColor Yellow
    exit 1
}
$info = Get-Item $Apk
Write-Host ("Using APK: {0}  ({1:N1} MB, built {2})" -f $info.FullName, ($info.Length / 1MB), $info.LastWriteTime)

# 2. Get the APK repo up to date
if (-not (Test-Path (Join-Path $RepoDir ".git"))) {
    git clone $RepoUrl $RepoDir
} else {
    git -C $RepoDir pull --ff-only
}

# 3. Copy the APK in under the fixed name, so the link never changes
Copy-Item $Apk (Join-Path $RepoDir "ExtremeIPTV.apk") -Force

# 3b. Write version.json so installed apps can tell a newer build exists.
#     The numbers come from the project's app\build.gradle.kts.
$gradle = Get-Content (Join-Path $ProjectDir "app\build.gradle.kts") -Raw
$vc = [regex]::Match($gradle, 'versionCode\s*=\s*(\d+)').Groups[1].Value
$vn = [regex]::Match($gradle, 'versionName\s*=\s*"([^"]+)"').Groups[1].Value
if ($vc -eq "") {
    Write-Host "Could not read versionCode from build.gradle.kts - version.json not updated." -ForegroundColor Yellow
} else {
    $json = '{"versionCode": ' + $vc + ', "versionName": "' + $vn + '", "url": "https://github.com/mtwarren1207/ExtremeIPTV-APK/raw/main/ExtremeIPTV.apk", "notes": ""}'
    Set-Content -Path (Join-Path $RepoDir "version.json") -Value $json -Encoding ascii
    Write-Host "version.json: build $vc ($vn)"
}

# 4. Commit and push only if something changed
git -C $RepoDir add ExtremeIPTV.apk version.json
$changed = git -C $RepoDir status --porcelain
if (-not $changed) {
    Write-Host "This APK is already published. Nothing to upload." -ForegroundColor Yellow
    exit 0
}
$stamp = Get-Date -Format "yyyy-MM-dd HH:mm"
git -C $RepoDir commit -m "Update APK ($stamp)"
git -C $RepoDir push

Write-Host ""
Write-Host "Done. Download link:" -ForegroundColor Green
Write-Host "https://github.com/mtwarren1207/ExtremeIPTV-APK/raw/main/ExtremeIPTV.apk"
