# build_native.ps1
#
# 离线构建本地模型插件所需的原生库（arm64-v8a）：
#   1) libMNN.so        —— 开启 MNN_BUILD_LLM 的 MNN 引擎
#   2) liblocalllm.so   —— 本插件的 JNI 桥（llm_jni.cpp）
#   3) libc++_shared.so —— 两者共用的 C++ 运行时
# 构建通过 -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON 与 16 KiB max-page-size
# 开启 ELF PT_LOAD 对齐；优先使用 ANDROID_NDK_HOME 或 ANDROID_NDK_ROOT。
# MNN 必须已 checkout 为源码锁定文件 mnn-source.json 中的 commit。
# 三者最终拷入 localllm/src/main/jniLibs/arm64-v8a/。
#
# 用法（在 messageAIHelper 目录下；先检出锁定的 MNN 源码）：
#   $lock = Get-Content .\localllm\mnn-source.json -Raw | ConvertFrom-Json
#   git clone --filter=blob:none --no-checkout https://github.com/alibaba/MNN.git .\localllm\build\mnn-src
#   git -C .\localllm\build\mnn-src fetch --depth=1 origin $lock.commit
#   git -C .\localllm\build\mnn-src checkout --detach $lock.commit
#   powershell -ExecutionPolicy Bypass -File .\localllm\build_native.ps1
# 可选：-NdkRoot <path> -Jobs 2 -Clean
# 前置：NDK r28c 28.2.13676358、CMake >=3.22 与 Ninja。

param(
    [string]$NdkRoot = "",
    [string]$MnnRoot = "",
    [string]$Cmake = "cmake",
    [string]$Ninja = "ninja",
    [string]$Abi = "arm64-v8a",
    [string]$ApiLevel = "26",
    [int]$Jobs = 2,
    [switch]$Clean
)

$ErrorActionPreference = "Stop"
$NinjaCommand = (Get-Command $Ninja -ErrorAction Stop).Source

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path          # ...\localllm
$jniLibs   = Join-Path $scriptDir "src\main\jniLibs\$Abi"
$cppDir    = Join-Path $scriptDir "src\main\cpp"
$sourceLock = Join-Path $scriptDir "mnn-source.json"
$sourceInfo = Get-Content $sourceLock -Raw | ConvertFrom-Json
if ($Abi -ne "arm64-v8a") { throw "该模块当前仅支持 arm64-v8a，实际请求：$Abi" }
if (-not $MnnRoot) { $MnnRoot = Join-Path $scriptDir "build\mnn-src" }
if (-not $NdkRoot) {
    if ($env:ANDROID_NDK_HOME -and (Test-Path (Join-Path $env:ANDROID_NDK_HOME "build\cmake\android.toolchain.cmake"))) {
        $NdkRoot = $env:ANDROID_NDK_HOME
    } elseif ($env:ANDROID_NDK_ROOT -and (Test-Path (Join-Path $env:ANDROID_NDK_ROOT "build\cmake\android.toolchain.cmake"))) {
        $NdkRoot = $env:ANDROID_NDK_ROOT
    } else {
        $sdkRoot = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } elseif ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA "Android\Sdk" }
        $NdkRoot = Join-Path (Join-Path $sdkRoot "ndk") "28.2.13676358"
    }
}
$mnnBuild  = Join-Path $scriptDir "build\mnn_$Abi"
$jniBuild  = Join-Path $scriptDir "build\jni_$Abi"

$toolchain = Join-Path $NdkRoot "build\cmake\android.toolchain.cmake"
if (-not (Test-Path $toolchain)) { throw "找不到 NDK toolchain: $toolchain" }
if (-not (Test-Path $MnnRoot))   { throw "找不到 MNN 源码: $MnnRoot（先运行脚本下方说明的锁定版本检出命令）" }
$actualMnnCommit = (& git -C $MnnRoot rev-parse HEAD).Trim()
if ($LASTEXITCODE -ne 0 -or $actualMnnCommit -ne $sourceInfo.commit) {
    throw "MNN 源码版本不符：需要 $($sourceInfo.tag) ($($sourceInfo.commit))，实际 $actualMnnCommit"
}
if ($Jobs -lt 1) { throw "Jobs 必须至少为 1" }

if ($Clean) {
    foreach ($d in @($mnnBuild, $jniBuild)) {
        if (Test-Path $d) { Remove-Item $d -Recurse -Force }
    }
}

function Invoke-Cmake([string[]]$CmakeArgs) {
    Write-Host ">> cmake $($CmakeArgs -join ' ')" -ForegroundColor Cyan
    & $Cmake @CmakeArgs
    if ($LASTEXITCODE -ne 0) { throw "cmake 执行失败（exit $LASTEXITCODE）" }
}

# ---------------- 1. 配置并构建 MNN ----------------
Write-Host "==== [1/3] 构建 libMNN.so (含 LLM 引擎) ====" -ForegroundColor Green
Invoke-Cmake @(
    "-S", $MnnRoot, "-B", $mnnBuild, "-G", "Ninja", "-DCMAKE_MAKE_PROGRAM=$NinjaCommand",
    "-DCMAKE_TOOLCHAIN_FILE=$toolchain",
    "-DCMAKE_BUILD_TYPE=Release",
    "-DANDROID_ABI=$Abi",
    "-DANDROID_PLATFORM=android-$ApiLevel",
    "-DANDROID_STL=c++_shared",
    "-DMNN_BUILD_SHARED_LIBS=ON",
    "-DMNN_SEP_BUILD=OFF",
    "-DMNN_BUILD_FOR_ANDROID_COMMAND=ON",
    "-DNATIVE_LIBRARY_OUTPUT=.",
    "-DNATIVE_INCLUDE_OUTPUT=.",
    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
    "-DCMAKE_SHARED_LINKER_FLAGS=-Wl,-z,max-page-size=16384",
    "-DMNN_BUILD_LLM=ON",
    "-DMNN_LOW_MEMORY=ON",
    "-DMNN_SUPPORT_TRANSFORMER_FUSE=ON",
    "-DMNN_BUILD_TEST=OFF",
    "-DMNN_BUILD_BENCHMARK=OFF",
    "-DMNN_BUILD_TOOLS=OFF",
    "-DMNN_BUILD_DIFFUSION=OFF",
    "-DMNN_BUILD_OPENCV=OFF",
    "-DMNN_IMGCODECS=OFF",
    "-DMNN_OPENCL=OFF",
    "-DMNN_USE_SSE=OFF",
    "-DMNN_LLM_BUILD_DEMO=OFF",
    "-DMNN_BUILD_AUDIO=OFF",
    "-DCMAKE_POLICY_VERSION_MINIMUM=3.5"
)
Invoke-Cmake @("--build", $mnnBuild, "--target", "MNN", "--parallel", "$Jobs")

# MNN 在 Android 下会把产物放到子目录（如 OFF/arm64-v8a），这里动态定位 libMNN.so
$libMnnSo = Get-ChildItem $mnnBuild -Recurse -Filter "libMNN.so" -File |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $libMnnSo) { throw "未找到构建产物 libMNN.so（目录：$mnnBuild）" }
$mnnLibDir = $libMnnSo.DirectoryName
Write-Host "libMNN.so -> $($libMnnSo.FullName)" -ForegroundColor Yellow

# ---------------- 2. 构建 liblocalllm.so ----------------
Write-Host "==== [2/3] 构建 liblocalllm.so (JNI) ====" -ForegroundColor Green
Invoke-Cmake @(
    "-S", $cppDir, "-B", $jniBuild, "-G", "Ninja", "-DCMAKE_MAKE_PROGRAM=$NinjaCommand",
    "-DCMAKE_TOOLCHAIN_FILE=$toolchain",
    "-DCMAKE_BUILD_TYPE=Release",
    "-DANDROID_ABI=$Abi",
    "-DANDROID_PLATFORM=android-$ApiLevel",
    "-DANDROID_STL=c++_shared",
    "-DMNN_ROOT=$MnnRoot",
    "-DMNN_LIB_DIR=$mnnLibDir",
    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
    "-DCMAKE_SHARED_LINKER_FLAGS=-Wl,-z,max-page-size=16384"
)
Invoke-Cmake @("--build", $jniBuild, "--parallel", "$Jobs")

$llvmBin = Join-Path $NdkRoot "toolchains\llvm\prebuilt\$((Get-ChildItem (Join-Path $NdkRoot "toolchains\llvm\prebuilt") -Directory | Select-Object -First 1).Name)\bin"
$readElf = Join-Path $llvmBin "llvm-readelf.exe"
$builtJni = Join-Path $jniBuild "liblocalllm.so"
$checker = Join-Path $scriptDir "build\verify_16kb.py"
& python $checker $readElf $libMnnSo.FullName $builtJni
if ($LASTEXITCODE -ne 0) { throw "原生库并非全部 PT_LOAD 16 KiB 对齐；不拷贝构建产物" }

# ---------------- 3. 汇总产物 ----------------
Write-Host "==== [3/3] 拷贝产物到 jniLibs ====" -ForegroundColor Green
New-Item -ItemType Directory -Force -Path $jniLibs | Out-Null

Copy-Item $libMnnSo.FullName $jniLibs -Force
Copy-Item (Join-Path $jniBuild "liblocalllm.so") $jniLibs -Force

$llvmStl = Get-ChildItem (Join-Path $NdkRoot "toolchains\llvm\prebuilt") -Directory |
    Select-Object -First 1
$cxxShared = Join-Path $llvmStl.FullName "sysroot\usr\lib\aarch64-linux-android\libc++_shared.so"
if (Test-Path $cxxShared) { Copy-Item $cxxShared $jniLibs -Force }
else { Write-Warning "未找到 libc++_shared.so: $cxxShared" }

Write-Host "完成，产物：" -ForegroundColor Green
Get-ChildItem $jniLibs | Select-Object Name, @{n = 'MB'; e = { [math]::Round($_.Length / 1MB, 2) } }
