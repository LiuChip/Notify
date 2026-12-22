# 构建与源码工具

`tools/` 只保留少量能够复用或验证源码的脚本，不保存 Android SDK、模拟器镜像、Docker 镜像、Gradle 缓存、APK 或真实设备材料。

## 目录说明

- `build_document_python_packages.py`：构建应用内文档解析依赖包；
- `check_no_bundled_ocr.py`：检查主 APK 是否重新捆绑已移除的 OCR 资源；
- `test_check_no_bundled_ocr.py`：上述检查的 Python 单元测试；
- `task33-cpython-spike/`：CPython 打包实验脚本，仅在需要复核运行时 payload 时使用；
- `task33-native-launcher/`：原生启动器实验代码，不属于普通发布流程；
- `termux/`：受限运行时 payload 的源码和许可证，正常开发不需要重新构建。

实验目录不是应用的公共 API，也不是用户运行应用所需的工具。实验性构建、设备验收、截图和临时日志应保存在本机忽略目录或 GitHub Issue/PR 中。

## 检查

```bash
python3 tools/check_no_bundled_ocr.py
PYTHONPATH=tools python3 -m unittest tools/test_check_no_bundled_ocr.py
```

需要构建 Android APK 时，请从仓库根目录使用 Gradle Wrapper；不要把本机 SDK、NDK 或生成目录复制到仓库。完整开发流程见根目录 [README.md](../README.md) 和 [CONTRIBUTING.md](../CONTRIBUTING.md)。
