param(
    [string]$Ref = "a7309679fed956cbe27856a5e013835b8c658db5",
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

Write-Host "Fetching pinned ggml-org/llama.cpp (shallow, ref=$Ref) into $TargetDir ..."
New-Item -ItemType Directory -Force -Path "$TargetDir" | Out-Null
git -C "$TargetDir" init
git -C "$TargetDir" remote add origin https://github.com/ggml-org/llama.cpp.git
git -C "$TargetDir" fetch --depth 1 origin $Ref
if ($LASTEXITCODE -ne 0) {
    throw "git fetch failed with exit code $LASTEXITCODE"
}
git -C "$TargetDir" checkout FETCH_HEAD
if ($LASTEXITCODE -ne 0) {
    throw "git checkout failed with exit code $LASTEXITCODE"
}

Write-Host "Done! Pinned llama.cpp commit:"
git -C "$TargetDir" rev-parse HEAD
Write-Host "Rebuild the Android project with:"
Write-Host "  `$env:JAVA_HOME = 'D:\Program Files\Android Studio\jbr'; .\gradlew.bat assembleDebug"
Write-Host "CMakeLists.txt will automatically detect app/src/main/cpp/llama.cpp and compile with HAVE_LLAMA_CPP=1."
