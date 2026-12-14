param(
    [string]$AndroidJar = ""
)

$ErrorActionPreference = "Stop"
$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
$WabotRoot = Split-Path -Parent $Here

function Resolve-AndroidJar([string]$Explicit) {
    if ($Explicit -and (Test-Path -LiteralPath $Explicit)) {
        return (Resolve-Path -LiteralPath $Explicit).Path
    }

    $candidates = @()
    if ($env:ANDROID_HOME) { $candidates += $env:ANDROID_HOME }
    if ($env:ANDROID_SDK_ROOT) { $candidates += $env:ANDROID_SDK_ROOT }

    $localProps = Join-Path $WabotRoot "local.properties"
    if (Test-Path -LiteralPath $localProps) {
        foreach ($line in Get-Content -LiteralPath $localProps) {
            if ($line -match '^\s*sdk\.dir\s*=\s*(.+)$') {
                $rawDir = $Matches[1].Trim()
                $rawDir = $rawDir -replace '\\\\', '\' -replace '\\:', ':'
                $candidates += $rawDir
            }
        }
    }

    if ($env:LOCALAPPDATA) {
        $candidates += (Join-Path $env:LOCALAPPDATA "Android\Sdk")
    }

    foreach ($sdk in $candidates) {
        if (-not $sdk) { continue }
        $p34 = Join-Path $sdk "platforms\android-34\android.jar"
        if (Test-Path -LiteralPath $p34) { return (Resolve-Path -LiteralPath $p34).Path }
        $platDir = Join-Path $sdk "platforms"
        if (Test-Path -LiteralPath $platDir) {
            $jars = Get-ChildItem -LiteralPath $platDir -Filter "android.jar" -Recurse -ErrorAction SilentlyContinue |
                Sort-Object FullName -Descending
            if ($jars -and $jars.Count -gt 0) {
                return $jars[0].FullName
            }
        }
    }
    return ""
}

$JarPath = Resolve-AndroidJar $AndroidJar
if (-not $JarPath) {
    [Console]::Error.WriteLine("WABOT_TEST_NO_ANDROID_JAR: Could not find android.jar. Pass path as arg or set ANDROID_HOME / local.properties.")
    exit 2
}

$MainSrc = Get-ChildItem -LiteralPath (Join-Path $WabotRoot "app\src\main\java\com\sobhit\wabot") -Filter "*.java" | ForEach-Object { $_.FullName }
$CloudSrc = Get-ChildItem -LiteralPath (Join-Path $WabotRoot "app\src\cloud\java\com\sobhit\wabot") -Filter "*.java" | ForEach-Object { $_.FullName }
$OfflineSrc = Get-ChildItem -LiteralPath (Join-Path $WabotRoot "app\src\offline\java\com\sobhit\wabot") -Filter "*.java" | ForEach-Object { $_.FullName }
$LlamaStub = Join-Path $Here "stubs\dev\ffmpegkit\llama\LlamaJNI.java"
$TestFile = Join-Path $Here "LogicTest.java"

$TempRoot = Join-Path ([System.IO.Path]::GetTempPath()) ("wabot-test-" + [Guid]::NewGuid().ToString("N"))
$OutCloud = Join-Path $TempRoot "cloud"
$OutOffline = Join-Path $TempRoot "offline"

try {
    New-Item -ItemType Directory -Force -Path $OutCloud | Out-Null
    New-Item -ItemType Directory -Force -Path $OutOffline | Out-Null

    Write-Host "Using android.jar: $JarPath"
    Write-Host "`n=== [1/2] Compiling & testing CLOUD flavor ==="
    & javac -encoding UTF-8 -cp $JarPath -d $OutCloud @MainSrc @CloudSrc $TestFile
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    & java -cp "$OutCloud;$JarPath" com.sobhit.wabot.LogicTest
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    Write-Host "`n=== [2/2] Compiling & testing OFFLINE flavor (with LlamaJNI stub) ==="
    & javac -encoding UTF-8 -cp $JarPath -d $OutOffline @MainSrc @OfflineSrc $LlamaStub $TestFile
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    & java -cp "$OutOffline;$JarPath" com.sobhit.wabot.LogicTest
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    Write-Host "`nALL CLOUD + OFFLINE UNIT TESTS PASSED"
} finally {
    if (Test-Path -LiteralPath $TempRoot) {
        Remove-Item -LiteralPath $TempRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}

