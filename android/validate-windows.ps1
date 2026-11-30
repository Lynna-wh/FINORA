# FINORA v1.1 - Safe Windows Android Build & Device Validation Script (Phase 2)
# Usage (from repository root):
#   powershell -ExecutionPolicy Bypass -File .\android\validate-windows.ps1
# Safe by design: never installs tools, never modifies system env vars, never deletes user data,
# never uninstalls apps, never resets databases, and never runs git commands.

[CmdletBinding()]
param(
    [switch]$SkipConnectedTests
)

$ErrorActionPreference = "Continue"
$AndroidRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$Timestamp = Get-Date -Format "yyyyMMdd-HHmmss"
$LogDir = Join-Path $AndroidRoot "validation-logs\$Timestamp"
New-Item -ItemType Directory -Path $LogDir -Force | Out-Null

$Summary = New-Object System.Collections.Generic.List[string]
$HasHardFailure = $false

function Write-Section($Title) {
    Write-Host ""
    Write-Host "=================================================================" -ForegroundColor Cyan
    Write-Host " $Title" -ForegroundColor Cyan
    Write-Host "=================================================================" -ForegroundColor Cyan
}

function Invoke-LoggedGradle {
    param(
        [string]$StageName,
        [string[]]$GradleArgs
    )
    $SafeName = ($StageName -replace '[^a-zA-Z0-9_-]', '_')
    $LogFile = Join-Path $LogDir "$SafeName.log"
    $CmdDisplay = ".\gradlew.bat $($GradleArgs -join ' ')"
    Write-Host "Running: $CmdDisplay" -ForegroundColor Yellow

    Push-Location $AndroidRoot
    try {
        "COMMAND: $CmdDisplay" | Out-File -FilePath $LogFile -Encoding UTF8
        & (Join-Path $AndroidRoot "gradlew.bat") @GradleArgs 2>&1 | Tee-Object -FilePath $LogFile -Append
        $ExitCode = $LASTEXITCODE
    } finally {
        Pop-Location
    }

    if ($ExitCode -eq 0) {
        $Summary.Add("[PASS] $StageName (cmd='$CmdDisplay', exit=$ExitCode, log=$LogFile)")
        Write-Host "[PASS] $StageName" -ForegroundColor Green
        return $true
    } else {
        $Summary.Add("[FAIL] $StageName (cmd='$CmdDisplay', exit=$ExitCode, log=$LogFile)")
        Write-Host "[FAIL] $StageName (exit=$ExitCode) -> see $LogFile" -ForegroundColor Red
        $script:HasHardFailure = $true
        return $false
    }
}

Write-Section "1. Windows Environment Pre-Flight Check"
$EnvLog = Join-Path $LogDir "00-environment.log"
$EnvReport = New-Object System.Collections.Generic.List[string]
$EnvReport.Add("OS: $([System.Environment]::OSVersion.VersionString)")
$EnvReport.Add("AndroidRoot: $AndroidRoot")

$JavaHome = $env:JAVA_HOME
$EnvReport.Add("JAVA_HOME: $(if ($JavaHome) { $JavaHome } else { '<NOT SET>' })")
Write-Host "JAVA_HOME = $(if ($JavaHome) { $JavaHome } else { '<NOT SET>' })"

$JavaExePath = $null
if ($JavaHome) {
    $CandidateJava = Join-Path $JavaHome "bin\java.exe"
    if (Test-Path $CandidateJava) {
        $JavaExePath = $CandidateJava
    } else {
        $EnvReport.Add("JAVA_HOME bin\java.exe: MISSING at $CandidateJava")
        Write-Host "[ERROR] JAVA_HOME is set, but $CandidateJava does not exist." -ForegroundColor Red
        $HasHardFailure = $true
    }
}

$JavaCmd = Get-Command java -ErrorAction SilentlyContinue
if (-not $JavaExePath -and $JavaCmd) {
    $JavaExePath = $JavaCmd.Source
}

if (-not $JavaExePath) {
    $EnvReport.Add("java: MISSING")
    Write-Host "[ERROR] 'java' not found in JAVA_HOME or PATH. Install JDK 17." -ForegroundColor Red
    $HasHardFailure = $true
} else {
    $JavaVerOut = (& $JavaExePath -version 2>&1) -join "`n"
    $EnvReport.Add("java executable: $JavaExePath")
    $EnvReport.Add($JavaVerOut)
    Write-Host $JavaVerOut
    if ($JavaVerOut -notmatch '"17\.') {
        $EnvReport.Add("java 17 check: WARNING (non-17 JDK detected)")
        Write-Host "[WARN] FINORA targets JDK 17 (AGP 8.7.2 + Gradle 8.9). Detected Java version differs." -ForegroundColor Yellow
    } else {
        $EnvReport.Add("java 17 check: OK")
    }
}

$SdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { $null }
$EnvReport.Add("ANDROID_HOME: $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { '<NOT SET>' })")
$EnvReport.Add("ANDROID_SDK_ROOT: $(if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { '<NOT SET>' })")
Write-Host "ANDROID_HOME = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { '<NOT SET>' })"
Write-Host "ANDROID_SDK_ROOT = $(if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { '<NOT SET>' })"

$Aapt2Exe = $null
if (-not $SdkRoot -or -not (Test-Path $SdkRoot)) {
    Write-Host "[ERROR] ANDROID_HOME / ANDROID_SDK_ROOT is missing or invalid." -ForegroundColor Red
    $HasHardFailure = $true
} else {
    $PlatformsDir = Join-Path $SdkRoot "platforms"
    $Platform35 = Join-Path $PlatformsDir "android-35"
    $BuildToolsDir = Join-Path $SdkRoot "build-tools"
    $BuildTools35 = Join-Path $BuildToolsDir "35.0.0"
    $PlatformToolsAdb = Join-Path $SdkRoot "platform-tools\adb.exe"

    $InstalledPlatforms = if (Test-Path $PlatformsDir) { (Get-ChildItem -Directory $PlatformsDir | Select-Object -ExpandProperty Name) -join ", " } else { "<none>" }
    $InstalledBuildTools = if (Test-Path $BuildToolsDir) { (Get-ChildItem -Directory $BuildToolsDir | Select-Object -ExpandProperty Name) -join ", " } else { "<none>" }

    $EnvReport.Add("Installed platforms: $InstalledPlatforms")
    $EnvReport.Add("platforms\android-35 present: $(Test-Path $Platform35)")
    $EnvReport.Add("Installed build-tools: $InstalledBuildTools")
    $EnvReport.Add("build-tools\35.0.0 present: $(Test-Path $BuildTools35)")
    $EnvReport.Add("adb.exe present: $(Test-Path $PlatformToolsAdb)")

    if (-not (Test-Path $Platform35)) {
        Write-Host "[ERROR] Android SDK Platform 35 missing at $Platform35 (found: $InstalledPlatforms)" -ForegroundColor Red
        $HasHardFailure = $true
    }
    if (-not (Test-Path $BuildTools35)) {
        Write-Host "[WARN] build-tools\35.0.0 not found (installed: $InstalledBuildTools)." -ForegroundColor Yellow
    } else {
        $CandidateAapt2 = Join-Path $BuildTools35 "aapt2.exe"
        if (Test-Path $CandidateAapt2) { $Aapt2Exe = $CandidateAapt2 }
    }
    if (-not $Aapt2Exe -and (Test-Path $BuildToolsDir)) {
        $Aapt2Exe = Get-ChildItem -Path $BuildToolsDir -Filter "aapt2.exe" -Recurse -ErrorAction SilentlyContinue | Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
    }
}

$AttachedSerials = @()
$AdbCmd = Get-Command adb -ErrorAction SilentlyContinue
if (-not $AdbCmd -and $SdkRoot) {
    $CandidateAdb = Join-Path $SdkRoot "platform-tools\adb.exe"
    if (Test-Path $CandidateAdb) { $AdbCmd = Get-Command $CandidateAdb -ErrorAction SilentlyContinue }
}
if ($AdbCmd) {
    $AdbVersionOut = (& $AdbCmd.Source version 2>&1) -join "`n"
    $EnvReport.Add("adb version:`n$AdbVersionOut")
    $AdbOut = (& $AdbCmd.Source devices -l 2>&1)
    $EnvReport.Add("adb devices -l:`n$($AdbOut -join "`n")")
    foreach ($Line in $AdbOut) {
        if ($Line -match '^([^\s]+)\s+device(\s|$)') {
            $AttachedSerials += $Matches[1]
        }
    }
    Write-Host "Connected authorized ADB devices: $($AttachedSerials.Count)"
    foreach ($Serial in $AttachedSerials) {
        $Rel = (& $AdbCmd.Source -s $Serial shell getprop ro.build.version.release 2>&1) -join ""
        $Sdk = (& $AdbCmd.Source -s $Serial shell getprop ro.build.version.sdk 2>&1) -join ""
        $Model = (& $AdbCmd.Source -s $Serial shell getprop ro.product.model 2>&1) -join ""
        $EnvReport.Add("Device [$Serial]: model=$Model android=$Rel (API $Sdk)")
        Write-Host "  - ${Serial}: $Model (Android $Rel, API $Sdk)"
    }
} else {
    $EnvReport.Add("adb: NOT FOUND")
    Write-Host "[WARN] adb not found on PATH or SDK platform-tools." -ForegroundColor Yellow
}

$EnvReport | Out-File -FilePath $EnvLog -Encoding UTF8

if ($HasHardFailure) {
    Write-Section "Pre-Flight Failed"
    Write-Host "Fix missing JDK 17 / JAVA_HOME or Android SDK Platform 35 before running Gradle tasks. Logs: $LogDir" -ForegroundColor Red
    exit 1
}

Write-Section "2. Gradle 8.9 Wrapper & Project Resolution"
$okVersion = Invoke-LoggedGradle -StageName "01-gradle-version" -GradleArgs @("--version", "--no-daemon")
$okProjects = if ($okVersion) { Invoke-LoggedGradle -StageName "02-gradle-projects" -GradleArgs @("projects", "--no-daemon") } else { $false }

Write-Section "3. Assemble Debug APK & Room Schema Export"
$okApk = if ($okProjects) { Invoke-LoggedGradle -StageName "03-assembleDebug" -GradleArgs @("assembleDebug", "--no-daemon", "--stacktrace") } else { $false }

$ApkPath = Join-Path $AndroidRoot "app\build\outputs\apk\debug\app-debug.apk"
if (Test-Path $ApkPath) {
    $ApkInfo = Get-Item $ApkPath
    $ApkHash = (Get-FileHash -Path $ApkPath -Algorithm SHA256).Hash
    $ApkTimestampUtc = $ApkInfo.LastWriteTimeUtc.ToString("yyyy-MM-ddTHH:mm:ssZ")
    if ($ApkInfo.Length -le 0) {
        $Summary.Add("[FAIL] app-debug.apk is empty (0 bytes) at $ApkPath")
        Write-Host "[FAIL] app-debug.apk is 0 bytes!" -ForegroundColor Red
        $HasHardFailure = $true
    } else {
        $Summary.Add("[ARTIFACT] app-debug.apk size=$($ApkInfo.Length) bytes sha256=$ApkHash modifiedUtc=$ApkTimestampUtc path=$ApkPath")
        Write-Host "APK verified: $ApkPath ($($ApkInfo.Length) bytes, UTC=$ApkTimestampUtc, SHA-256=$ApkHash)" -ForegroundColor Green
        if ($Aapt2Exe) {
            $BadgingOut = (& $Aapt2Exe dump badging $ApkPath 2>&1) -join "`n"
            $BadgingLog = Join-Path $LogDir "03b-apk-badging.log"
            $BadgingOut | Out-File -FilePath $BadgingLog -Encoding UTF8
            $PkgMatch = $BadgingOut -match "package:\s+name='com\.finora\.finance'\s+versionCode='2'\s+versionName='1\.1\.0'"
            if ($PkgMatch) {
                $Summary.Add("[APK-META] Verified package=com.finora.finance versionCode=2 versionName=1.1.0 via aapt2")
                Write-Host "APK metadata verified via aapt2: com.finora.finance v1.1.0 (versionCode=2)" -ForegroundColor Green
            } else {
                $Summary.Add("[WARN] aapt2 badging did not match expected com.finora.finance v1.1.0 (versionCode=2); see $BadgingLog")
                Write-Host "[WARN] Check $BadgingLog for APK metadata mismatch." -ForegroundColor Yellow
            }
        } else {
            $Summary.Add("[WARN] aapt2.exe not found under SDK build-tools; APK manifest metadata inspection skipped.")
        }
    }
} elseif ($okApk) {
    $Summary.Add("[FAIL] assembleDebug exited 0 but app-debug.apk not found at $ApkPath")
    $HasHardFailure = $true
}

$SchemaV3 = Join-Path $AndroidRoot "app\schemas\com.finora.finance.data.local.FinoraDatabase\3.json"
if (Test-Path $SchemaV3) {
    $Summary.Add("[SCHEMA] Room v3 schema exported: $SchemaV3")
    Write-Host "Room schema v3 verified: $SchemaV3" -ForegroundColor Green
}

Write-Section "4. Execute Android JVM Unit Tests"
$okUnit = if ($okProjects) { Invoke-LoggedGradle -StageName "04-testDebugUnitTest" -GradleArgs @("testDebugUnitTest", "--no-daemon", "--stacktrace") } else { $false }
$UnitXmlDir = Join-Path $AndroidRoot "app\build\test-results\testDebugUnitTest"
if (Test-Path $UnitXmlDir) {
    $Summary.Add("[REPORT] Unit test XML directory: $UnitXmlDir")
}

Write-Section "5. Execute Instrumentation Tests (connectedDebugAndroidTest)"
if ($SkipConnectedTests) {
    $Summary.Add("[SKIP] 05-connectedDebugAndroidTest skipped by -SkipConnectedTests switch.")
    Write-Host "[SKIP] connectedDebugAndroidTest skipped (-SkipConnectedTests)." -ForegroundColor Yellow
} elseif ($AttachedSerials.Count -eq 0) {
    $Summary.Add("[SKIP] 05-connectedDebugAndroidTest skipped (0 authorized ADB devices/emulators connected).")
    Write-Host "[SKIP] No authorized ADB device/emulator attached. Connect a device or start an emulator and re-run." -ForegroundColor Yellow
} elseif ($okApk) {
    $null = Invoke-LoggedGradle -StageName "05-connectedDebugAndroidTest" -GradleArgs @("connectedDebugAndroidTest", "--no-daemon", "--stacktrace")
    $AndroidTestXmlDir = Join-Path $AndroidRoot "app\build\outputs\androidTest-results\connected"
    if (Test-Path $AndroidTestXmlDir) {
        $Summary.Add("[REPORT] Instrumentation XML directory: $AndroidTestXmlDir")
    }
}

Write-Section "Validation Summary"
$SummaryPath = Join-Path $LogDir "SUMMARY.txt"
$Summary | Tee-Object -FilePath $SummaryPath
Write-Host ""
Write-Host "All logs written to: $LogDir" -ForegroundColor Cyan

if ($HasHardFailure) { exit 1 } else { exit 0 }
