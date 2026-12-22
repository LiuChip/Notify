# Notify 本地模型运行模块

`localllm` 是 Notify 的可选 Android Library 模块，用于在设备上运行本地语言模型。它通过 MNN 原生运行时提供推理能力，目前仅为 `arm64-v8a` 设备提供原生库。

## 运行方式

- APK 不内置模型权重。用户可在 AI 模型设置页导入模型插件 ZIP。
- 导入的插件保存在应用私有目录 `filesDir/plugins`。插件包含 `plugin.json` 和入口配置引用的模型文件。
- 当前模型在首次需要时加载。切换模型时会释放此前加载的引擎。
- 本地 OpenAI-compatible HTTP 服务仅绑定 `127.0.0.1`，默认端口为 `8090`。
- 服务提供 `POST /v1/chat/completions` 文本请求和 `GET /v1/models`。它不会监听局域网，也不提供图片输入。
- 本地模型插件计入应用数据 300 MB 硬上限。用户工具包和专属依赖单独计量。

## 模块结构

```text
localllm/
├── build.gradle.kts
├── build_native.ps1
├── mnn-source.json
└── src/main/
    ├── cpp/llm_jni.cpp
    ├── jniLibs/arm64-v8a/
    │   ├── libMNN.so
    │   ├── liblocalllm.so
    │   └── libc++_shared.so
    └── java/com/example/qqaihelper/localllm/
        ├── LocalLlmEngine.kt
        ├── LocalLlmManager.kt
        ├── LocalLlmServer.kt
        └── PluginManager.kt
```

Kotlin namespace 作为内部源码标识保留。Android applicationId 和产品显示名称见根目录的 [README](../README.md)。

## 重建原生库

仓库中包含预编译原生库。重建时需要 Android NDK `28.2.13676358`、CMake `3.22` 或更高版本，以及 Ninja。`mnn-source.json` 锁定 MNN 仓库及提交。

在 Notify 仓库根目录的 PowerShell 中运行以下命令。

```powershell
$lock = Get-Content .\localllm\mnn-source.json -Raw | ConvertFrom-Json
git clone --filter=blob:none --no-checkout $lock.repository .\localllm\build\mnn-src
git -C .\localllm\build\mnn-src fetch --depth=1 origin $lock.commit
git -C .\localllm\build\mnn-src checkout --detach $lock.commit
powershell -ExecutionPolicy Bypass -File .\localllm\build_native.ps1
```

脚本会校验锁定的源码提交，只构建 `arm64-v8a`，并在拷贝产物前验证 ELF 段的 16 KiB 对齐。`-NdkRoot`、`-Jobs` 和 `-Clean` 可分别指定 NDK 路径、并行任务数和本地构建清理。ELF 对齐检查不替代 APK ZIP 对齐检查或设备验收。
