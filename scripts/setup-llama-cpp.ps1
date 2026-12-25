param(
    [string]$Ref = "master",
    [switch]$Clean
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$TargetDir = Join-Path $RepoRoot "app\src\main\cpp\llama.cpp"

if ($Clean -and (Test-Path -LiteralPath $TargetDir)) {
    Write-Host "Removing existing llama.cpp directory: $TargetDir"
    Remove-Item -LiteralPath $TargetDir -Recurse -Force
}

if (Test-Path -LiteralPath (Join-Path $TargetDir "CMakeLists.txt")) {
    Write-Host "llama.cpp already present at: $TargetDir"
    exit 0
}

Write-Host "Cloning ggml-org/llama.cpp (shallow, ref=$Ref) into $TargetDir ..."
git clone --depth 1 --branch $Ref https://github.com/ggml-org/llama.cpp.git "$TargetDir"
if ($LASTEXITCODE -ne 0) {
    throw "git clone failed with exit code $LASTEXITCODE"
}

Write-Host "Done! Rebuild the Android project with:"
Write-Host "  `$env:JAVA_HOME = 'D:\Program Files\Android Studio\jbr'; .\gradlew.bat assembleDebug"
Write-Host "CMakeLists.txt will automatically detect app/src/main/cpp/llama.cpp and compile with HAVE_LLAMA_CPP=1."
