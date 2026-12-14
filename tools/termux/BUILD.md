# Task 32 bootstrap payload

This directory defines a reproducible, offline packaging boundary for Android ARM64 CPython. It does **not** fetch or execute Termux scripts. Build a reviewed Termux/CPython checkout separately, pinning the `termux-packages` commit, container image digest, NDK `28.2.13676358`, SDK platform 35+, CPython version, and local patches; record those values in the staged `MANIFEST.sha256` and review them before running the packager.

## Layout contract

`build_bootstrap.sh NDK STAGE [OUT]` expects (OUT is resolved to an absolute path):

```
STAGE/bin/python3       # AArch64 PIE executable, installed as APK native payload
STAGE/lib/python3/python314.zip    # required CPython 3.14 standard-library archive
STAGE/lib/python3/site-packages/** # optional reviewed pure-Python wheels
STAGE/MANIFEST.sha256   # hashes and pinned source metadata
```

Output is `OUT/jniLibs/arm64-v8a/libpython3.so` (a PIE executable despite the Android `jniLibs` naming convention) and `OUT/bootstrap-arm64-v8a.zip` containing only data. The APK-installed executable must be launched from `applicationInfo.nativeLibraryDir`; writable `filesDir/termux` contains ZIP data, scripts, and pure-Python packages only. No runtime native loading from writable storage is supported.

The data ZIP is deterministic and has a sibling SHA-256 file. Do not create or commit a checksum until a real payload is built. `verify_bootstrap.sh` checks the data ZIP and every ELF staged under `OUT/jniLibs/arm64-v8a/`. It checks AArch64, ELF type, 16 KiB load alignment, the launcher’s Android interpreter and all declared `DT_NEEDED` dependencies. Stage bundled libraries beside the launcher before verification. Run the Android launch tests below to verify interpreter startup and native modules loaded at runtime.

## Include a verified payload in an APK

Run the verifier with the pinned NDK's `llvm-readelf` on `PATH`. Then pass the same output directory to Gradle:

```sh
bash tools/termux/verify_bootstrap.sh "$OUT"
bash ./gradlew :app:assembleDebug -PtermuxPayloadDir="$OUT"
```

Gradle checks that the expected files exist and verifies the ZIP's SHA-256 before staging it. This integrity check does not replace the offline verifier's ZIP structure and native executable checks. It packages the ZIP and its digest as assets, and native files from `OUT/jniLibs` as APK native libraries. Omit the property for a build without the runtime. Do not combine it with either Task 33 probe option.

## Verify startup on Android

Use a disposable ARM64 test target for the opt-in startup check. The connected task manages installation and removal of the automation package. For shared phones, see the [isolated device procedure](../../docs/superpowers/plans/evidence/batch-7/device-acceptance.md).

```sh
bash ./gradlew :app:connectedDebugAndroidTest \
  -PacceptanceTarget=automation \
  -PtermuxPayloadDir="$OUT" \
  -Pandroid.testInstrumentationRunnerArguments.class=com.example.qqaihelper.agent.PackagedPythonIntegrationTest \
  -Pandroid.testInstrumentationRunnerArguments.packagedPython=true
```

Check that the current suite reports nine passing tests and zero skips. It opens the digest and archive from the installed APK, starts the interpreter with the app's normal loader and runner, and checks script execution, SSL initialization, zlib, SQLite, organizer transaction rollback, and DOCX, PDF, and XLSX previews. A generated 60-page PDF checks chunk boundaries, page order, all 28 lines per page and workspace cleanup. Repeat the suite with the pinned Termux build intended for release and record its provenance separately.

## Reproducibility and safety

- No Docker daemon is required by these scripts; if using a container, pin its digest and execute only reviewed build instructions.
- Use NDK clang with `-fPIE -pie -Wl,-z,max-page-size=16384`; preserve app `targetSdk = 37` and legacy JNI packaging.
- Keep GPL and third-party notices under `tools/termux/licenses/` and list each source/license/hash in `MANIFEST.sha256`.
- Build twice from clean trees and compare ZIP/ELF SHA-256. Record APK size, install size/time, and API 35+ ARM64 test evidence. A missing or untrusted payload is a build failure, not a placeholder success.

## Current status

No release payload is checked in. The release reproducibility gate requires a reviewed stage assembled from the pinned source, toolchain, patches, and dependencies.

### Release input inventory

The locally cached Linux NDK r28c ZIP passed SHA-256 verification (`dfb20d396df28ca02a8c708314b814a4d961dc9074f9a161932746f815aa552f`). Termux's parent commit `2de2878d08bd90ec345d1d37b61f79885cf16c4d` immediately before the r29 transition still pairs r28c with Python 3.12.12. The inspected first Python 3.14 recipe (`b4bbc294d9e6b934bcc901c4846a641589e9f586`) uses r29 and the Python 3.14.10 bump (`c967baa883a6819a4dcaff352275d6efdac2bbcc`) uses r30. The current package recipe and the project's r28c stage gate therefore need an explicit compatibility decision and a fresh Android test run.

The following PyPI wheels were downloaded and verified against their SHA-256 pins. Retain the complete `.dist-info` directories, including the notices listed below, when assembling the release data stage. The four wheels have also passed ZIP integrity checks.

| Wheel | SHA-256 | Notices inside `.dist-info` |
| --- | --- | --- |
| `pypdf-7.1.0-py3-none-any.whl` | `47cca6b24bdcf4c4d65b5f7b8b972535c61710a061261e737688777cfd9a7bfb` | `licenses/LICENSE` |
| `openpyxl-3.1.5-py2.py3-none-any.whl` | `5282c12b107bffeef825f4617dc029afaf41d0ea60823bbb665ef3079dc79de2` | `LICENCE.rst` |
| `et_xmlfile-2.0.0-py3-none-any.whl` | `7a91720bc756843502c3b7504c77b8fe44217c85c537d85037f0f536151b2caa` | `AUTHORS.txt`, `LICENCE.python`, `LICENCE.rst` |
| `defusedxml-0.7.1-py2.py3-none-any.whl` | `a352e7e428770286cc899e2542b6cdaedb2b4953ff269a210103ec58f6198a61` | `LICENSE` |

The experimental payload with all four wheel metadata directories passed 8 runtime and 33 organizer tests on an ARM64 Android 15 emulator, with zero failures or skips. The APK contained the verified data ZIP byte for byte. Two fresh packaging runs from copies of the same stage produced identical ZIPs and native-library directories. The ZIP SHA-256 is `118730b6d70a6db335e9b67de9bdcd0666ff3a9c80442c8da7d9df65366ef351`. The same payload also passed all eight runtime tests on an ARM64 Android 15 emulator with a 16 KiB page size. The debug APK measured 23,957,713 bytes, passed APK Signature Scheme v2 and 16 KiB ZIP alignment checks, and all 32 ARM64 ELF libraries had LOAD alignment of 16 KiB or greater. Independent clean-source builds and physical-device tests remain pending.

### Reassemble the experimental r30 payload

Place the six `.deb` files listed below in one input directory and the four pinned wheels in another. Make the pinned `linux/amd64` builder image available locally. Supply the NDK r28c directory for `llvm-readelf` and use an output path that does not exist. The byte-for-byte ZIP comparison was verified with host Python 3.14.4 and zlib 1.2.12. ZIP compression bytes may vary with the host zlib version.

```sh
bash tools/termux/repack_experimental.sh "$DEB_DIR" "$WHEEL_DIR" "$NDK_DIR" "$NEW_OUTPUT_DIR"
```

The script checks each package digest, runs the container without network access, and writes the verified archive and `NATIVE-SHA256SUMS` under `NEW_OUTPUT_DIR/payload`. It reproduced the emulator-tested ZIP and all 29 staged ARM64 ELFs byte for byte. The 564-member standard-library ZIP matched independently, and each staged ELF's `.text` digest matched its source ELF. NDK r28c verifies the ELF layout here. The cached binaries were produced by the experimental r30 build, whose full build-time APT dependency snapshot is still required for clean-source qualification. The [notice inventory](licenses/README.md) records the sources and hashes of the runtime license copies.

Two earlier packaging runs produced byte-identical data ZIPs and staged launcher copies. The ZIP SHA-256 is `c39be45163267dcb0ac08233f02d6e5bf0afbf6baca60bb41be888ef25080b1b` and the launcher SHA-256 is `ab4e48dde5643bf60195972148bb0d7b8d2086b0a03821cb3e96b17a8b4dde49`. This checks packaging determinism for a fixed input stage. The later experimental XLSX payload uses data ZIP SHA-256 `43854ea890cd835a950cd78ae926e8dc2317742f04a79781e94deafb92ab470f`. Two independent release builds covering the extensions and dependencies remain pending.

### Upstream builder extraction probe

The experimental upstream checkout `ee0f661dc396036e091e0c2b46d6bf7f0923c8e1` uses NDK r30 and is not a replacement for the release pins above. In the disposable `linux/amd64` builder pinned to `sha256:8ccc8295d548427a202f81e798badf4a2b55193f91887c0cfa06ef5542da80aa`, the upstream build downloaded `libandroid-support_29-1_aarch64.deb` but failed before compilation: GNU tar reported `Cannot mkdir: Function not implemented` for `./data/data` while extracting the dependency.

A synthetic XZ tar archive with a `./data/data/probe` member reproduced the same error with GNU tar using the upstream extraction flags (exit 2). In the same container, `bsdtar -xf` unpacked the archive into a separate temporary directory (exit 0), and `cmp` confirmed that the extracted file matched the original. This isolates a difference in the extraction path; it does not prove a kernel root cause or establish that bsdtar preserves the dependency installation semantics. A follow-up in the same pinned image extracted the real `libandroid-support_29-1_aarch64.deb` (SHA-256 `f2f145d6135ad4843ac9670153be3e3944dc1e6f1736d46d2306c28f2b86f517`) with `bsdtar --no-same-owner -xf` into a temporary destination. The extracted `data/data/com.termux/files/usr/lib/libandroid-support.so` matched the archive member byte for byte; a preexisting `data/data` directory kept mode `0700` and its marker file. The real package contained no links, so a separate synthetic archive verified a relative symlink, a hard link, and their target contents.

A follow-up used the same verified `.deb` at the actual dependency install path in a disposable container without host mounts. With only the `./` member skipped, `bsdtar` preserved `/` but reset the modification times of `/data` and `/data/data` to the archive timestamps. After skipping the explicit entries for those two preexisting directories as well, all three parents retained their mode, UID, GID, and modification time. The extracted library still matched the archived bytes, and the preexisting marker was unchanged. The exact probe command was:

```sh
bsdtar --no-same-owner -s ',^\./$,,' -s ',^\./data/$,,' \
  -s ',^\./data/data/$,,' -xf "$archive" -C /
```

This was a single-package probe with the target library directory already present. It did not execute package code or establish metadata preservation across the complete dependency set.

An experimental `./build-package.sh -I -a aarch64 python` retry used the same checkout and builder pins. The checkout was transferred as a Git archive and unpacked with `bsdtar` in a disposable container. In `scripts/build/termux_step_get_dependencies.sh`, only the Debian branch's `tar xJ --no-overwrite-dir --transform='s#^.$#data#' -C /` was replaced with the probe command above, using `-xf -` to retain the existing `ar p` pipe. The edited script passed `bash -n`. The build extracted the Debian dependencies from `libandroid-support` through `pzstd` and downloaded the CPython 3.14.10 source. It then exited 2 during GNU tar extraction of that source archive, reporting `tar: Android/testbed: Cannot mkdir: Function not implemented` among other errors. This retry did not reach compilation or produce a payload. The experimental r30 image and dependency resolution do not replace the release toolchain and dependency pins.

A separate probe verified the two source archives against the pinned recipe's SHA-256 values: `Python-3.14.10.tar.xz` (`de414a57119abef52784d8993e341d53aed635fc2b05c2607d9f98a2c5b72032`) and Debian `python3-defaults` at `f358ab52bf2932ad55b1a72a29c9762169e6ac47` (`3b7a76c144d39f5c4a2c7789fd4beb3266980c2e667ad36167e1e7a357c684b0`). In a fresh directory, `bsdtar -xf` preserved the recipe's `--strip-components=1` for CPython and `--strip-components=0` for the Debian archive. The resulting `configure` was executable, the CPython wrapper directory was absent, and `Lib/sqlite3/__init__.py` and the nested `debian/control` matched the corresponding archive members byte for byte.

A subsequent build retained the Debian dependency workaround and changed only the tar invocation in `scripts/build/get_source/termux_unpack_src_archive.sh` from `tar xf` to `bsdtar -xf`. Both patched scripts passed `bash -n`. The 110-second run exited 124 during the CPython source download, before reaching the patched source extraction call. The isolated probe therefore verifies layout and selected bytes, not successful integration into the full build. A follow-up preloaded both checksum-verified archives in `$HOME/.termux-build/python/cache` before starting the same experimental build. The retry completed dependency and source extraction and reached `Applying patch: hardcode-android-api-level.diff`, then exited 1 because the r30 toolchain setup could not mount its `fuse-overlayfs` overlay (`fuse: device /dev/fuse not found. Kernel module not loaded?`). The container ran without additional device access or privileges. No compilation or release payload was verified.

A follow-up synthetic toolchain probe ran in the same pinned amd64 builder without `/dev/fuse` or additional privileges. Copying a fixture with `cp -a --reflink=auto "$source/." "$destination/"` preserved a relative symlink, an internal hardlink and an executable file. Running the copied executable through the symlink succeeded, and rewriting a copied sysroot header left the source header unchanged. This first probe verified copy semantics only.

A subsequent probe verified the upstream Linux NDK r30 ZIP against SHA-256 `753611f410d002cfcd3f3dc2ef49aad532089d3180b436c060a90bf0fcb64df2` and extracted its complete `toolchains/llvm/prebuilt/linux-x86_64` tree in the same disposable builder. With no `/dev/fuse` and no additional privileges, the probe copied the tree, confirmed NDK revision `30.0.16248370`, and copied the API 26 AArch64 compiler wrapper to its unversioned name in the writable tree only. That wrapper compiled and linked a C program using `<stdio.h>`; `llvm-readelf` reported `AArch64` and `/system/bin/linker64`. This did not exercise the full Termux sysroot patch sequence, compile Termux Python, or run the resulting executable on Android.

The next probe ran `termux_setup_toolchain_30` from the pinned checkout with only its FUSE mount block replaced by the same copy operation. The checkout and NDK archive were read-only inputs; the writable compiler tree was private to the disposable container. With the upstream SHA-256-verified `termux-elf-cleaner` v3.0.1, all 17 NDK patches and ELF cleanup completed, and the upstream initialization marker was written. The source `zlib.h` remained present while the copied sysroot's header was removed as expected. The initialized compiler linked an API 26 executable whose ELF header reported `AArch64` and `/system/bin/linker64`. This isolates the mount workaround from the package build: it does not yet demonstrate a successful `build-package.sh` run or an Android execution test.

A full `build-package.sh -I -j 2 -a aarch64 python` retry combined the two extraction workarounds with the mountless r30 initialization. It passed the NDK patch and ELF cleanup stages and applied the Python package patches through `debpython.patch`. It then exited 2 while provisioning the separate host Python required for cross-compilation: `scripts/build/setup/termux_setup_build_python.sh` invokes GNU tar independently of the target source extractor, and extraction again failed with `Cannot open: Function not implemented` and `Cannot mkdir: Function not implemented`. A subsequent retry replaced that host-only extraction with `bsdtar`, preserving archive verification and `--strip-components=1`. It passed extraction and host configuration and reached native host CPython compilation under `clang-21`. The nine-minute build deadline expired during compilation of the host `Objects/*.o` files (exit 124); the ARM64 target package was not produced. The host build uses `make -j "$(nproc)"` independently of the outer `build-package.sh -j 2` setting.

The host build was then split out into a workspace-local cache and run with `make -j 2 install` in the same pinned amd64 builder. The first 180-second invocation timed out; the resumed run reported 82 existing object paths and finished within its 420-second deadline. The installed host CPython reported version 3.14.10, loaded OpenSSL 3.5.5 and SQLite 3.46.1, and returned the expected row from `SELECT 1` against an in-memory database. In a fresh disposable builder, the unmodified upstream `termux_setup_build_python` function selected this prefix via the `python-3.14` cache entry without calling its download function. The same imports and query passed with the cache mounted read-only at `/cache`, its original installation path. This verifies the host build dependency and its cache handoff, not the ARM64 target package.

A full package retry mounted the same host prefix read-only and used the upstream cache entry. CPython configure accepted `python3.14` as its build interpreter, detected Python 3.14.10 for regeneration, confirmed cross-compilation for `aarch64-linux-android` (API 24), and enabled the `_sqlite3` and `_ssl` extension builds. After compiling and linking target code, the run reached `make sharedinstall` and began installing AArch64 extension modules. The 12-minute deadline interrupted that step (`make: *** [Makefile:2574: sharedinstall] Terminated`, exit 124), before any `.deb` was exported. A subsequent attempt should allow more time for installation and packaging or retain the target build tree for resumption. This run did not produce a package or verify Android execution.

A 24-minute retry attempted to persist `~/.termux-build` through a macOS workspace bind mount. It exited 1 while copying the NDK sysroot, before target compilation: the Linux NDK archive contains eight netfilter header pairs whose names differ only by case, and the bind mount treats each pair as one file. The disposable builder's Linux filesystem preserved both names. A small checkpoint written as a single `bsdtar` archive to the workspace and restored to a fresh Linux directory preserved both files' distinct contents and the relative symlink between the fixture entries. Keep the working sysroot on a case-sensitive Linux filesystem and write checkpoints as archives, not as extracted directories on the workspace mount. This probe verified archive behavior only, not restoration of the complete build state or production of an ARM64 package.

The next retry kept the sysroot, source and build tree on the container's case-sensitive Linux filesystem and mounted only the host interpreter cache and the export directory. Target installation progressed past `sharedinstall` and reached license staging. The build then exited 2 in `termux_step_copy_into_massagedir`: the GNU tar extraction side of the copy pipeline failed with `Function not implemented` on files, directories and symlinks. The failure handler preserved the target build tree as a 191,595,008-byte archive. Inspection confirmed `build/Makefile`, an AArch64 Python ELF executable requesting `/system/bin/linker64`, and AArch64 `_ssl` and `_sqlite3` shared objects. No `.deb` was exported. The checkpoint does not include the installed prefix and has not been used to resume packaging.

The following retry changed only the extraction side of that copy pipeline to `bsdtar`, preserving the GNU tar producer and its timestamp and exclude filters. A fixture in the pinned builder confirmed that staging preserves file contents and relative symlinks and excludes files older than the build stamp, `tmp`, and `__pycache__`. The full ARM64 run then reached `termux - build of 'python' done`: the symbol checker examined 80 ELF files and reported zero files with undefined symbols after exclusions. The wrapper nevertheless exited 1 because it looked for `debs/*.deb`, while the pinned `build-package.sh` defaults to `output/`. The disposable container exited without exporting any packages. The next run explicitly passed `-o /output` and completed with exit 0. `dpkg-deb` confirmed the main package was `python` version `3.14.10-2`, architecture `aarch64`. The main package, `python-static` (aarch64), and `python-ensurepip-wheels` (all) were exported; all three passed SHA-256 verification both inside the builder and on the host. These are experimental r30 Termux packages, not an app bootstrap. Dependency staging, release-pin reproducibility, and Android execution from the APK remain unverified.

Inspecting the exported main package with `readelf` found 75 native CPython extensions. The launcher requests `/system/bin/linker64`, needs `libandroid-support.so` and `libpython3.14.so`, and carries the Termux prefix in its `RUNPATH`. The three extensions needed for an initial smoke test add non-system dependencies: `_ssl` needs `libssl.so.3` and `libcrypto.so.3`; `_sqlite3` needs `libsqlite3.so`; `zlib` needs `libz.so.1`. The package also contains a shared library named `libpython3.so`, distinct from the PIE launcher that this app expects under the same filename. Do not copy the entire Termux `lib` directory into `jniLibs`. For an APK trial, explicitly map the launcher and reviewed dependencies, resolve transitive dependencies and APK filename constraints, and keep extension modules in the APK native-library directory rather than the writable bootstrap ZIP. This is an ELF inventory only; it does not demonstrate Android linker or Python import success.

For the initial smoke test, extract the Python package and four cached ARM64 dependency packages into a fresh Linux directory. The dependency package filenames match those in the build log; the hashes below identify the local inputs inspected and do not establish that separately downloaded copies from the earlier build are byte-identical.

| ARM64 package | SHA-256 of inspected `.deb` |
| --- | --- |
| `python_3.14.10-2_aarch64.deb` | `a9558683c63e5900eb771f0fc6162743c3900ea7fbb4afbceb44083e33778c56` |
| `libandroid-support_29-1_aarch64.deb` | `f2f145d6135ad4843ac9670153be3e3944dc1e6f1736d46d2306c28f2b86f517` |
| `zlib_1.4_aarch64.deb` | `e3027565ae50bcd8ba5113c988b589754ae192c9cc3e6afbe3e4ed7c06b2598e` |
| `openssl_1:3.6.5_aarch64.deb` | `a2fb7856875e63ef6b90442752e05974813372c3ca86d2513a78ea43c67a0f8b` |
| `libsqlite_3.54.1-2_aarch64.deb` | `3f6368dbaa1faf4d6edf2844f6312d5eea25ebf1aea5912bd5cf622f7cb0083c` |
| `libexpat_2.11.0_aarch64.deb` (added for the DOCX trial) | `ac744cb7cd047997da4410ca11d356ca9c952aa474b14a0032414d5677e0fbf1` |

For the offline reconstruction, use `dpkg-deb --fsys-tarfile` piped into `bsdtar -xf -` to collect the six verified packages under one scratch root. Copy the native files from `data/data/com.termux/files/usr` with `cp -L` so `libexpat.so.1` resolves to `libexpat.so.1.14.0`. Map `bin/python3.14` to `libpython3.so`, and map the app's CPython extension allowlist from `lib/python3.14/lib-dynload/<module>.cpython-314-aarch64-linux-android.so` to `libpython_ext_<module>.so`. Keep `libpython3.14.so`, `libandroid-support.so` and `libsqlite3.so` under their original names. Map `libexpat.so.1`, `libz.so.1`, `libssl.so.3` and `libcrypto.so.3` to `libtermux_expat.so`, `libtermux_z.so`, `libtermux_ssl.so` and `libtermux_crypto.so` respectively.

Using `patchelf` 0.18.0 in that image, invoke `--set-soname` on the four renamed libraries, then `--remove-rpath` on any copy with a search path, then `--replace-needed` for each renamed dependency in the remaining `DT_NEEDED` order. Apply each operation separately. Use `--page-size 16384` for these operations, with `--page-size 65536` for `libtermux_expat.so`, `libpython_ext_binascii.so` and `libpython_ext_pyexpat.so` to reproduce the staged bytes. This option governs ELF rewriting. The APK was also tested on a 16 KiB Android emulator.

Recreate `python314.zip` as a stored ZIP with the default `ZipInfo` timestamp, in sorted path order. Add regular, non-symlink `.py` sources from the package's `lib/python3.14` using their paths relative to that directory. Skip `site-packages`, `test`, `config-3.14-aarch64-linux-android` and `lib-dynload`. The resulting archive hashes to `d2783fa339f25a6c1aad0efe4ed2ded1e9e3abe0969171b72f3c1d0683b772fe`. All 285 files from the four pinned wheels, including metadata and license files, also matched the experimental APK data ZIP byte for byte.

Starting with the launcher and the `_ssl`, `_sqlite3`, and `zlib` extensions, recursively resolving `DT_NEEDED` within the extracted prefix found six bundled libraries: `libandroid-support.so`, `libpython3.14.so`, `libssl.so.3`, `libcrypto.so.3`, `libsqlite3.so`, and `libz.so.1`. All ten inspected ELF files were AArch64. The only dependencies left to the Android system were `libc.so`, `libm.so`, `libdl.so`, and `liblog.so`. This verifies the static dependency graph for those four entry points only. At this stage, APK naming, Python's discovery of native modules, runtime-loaded dependencies, and Android execution were still unverified.

The experimental APK trial mapped the PIE launcher to `libpython3.so` and the three extension modules to `libpython_ext__ssl.so`, `libpython_ext__sqlite3.so`, and `libpython_ext_zlib.so`. On copies of the original ELFs only, `patchelf` removed Termux search paths and rewrote the versioned OpenSSL and zlib SONAMEs and their consumers' `DT_NEEDED` entries to `libtermux_ssl.so`, `libtermux_crypto.so`, and `libtermux_z.so`. Static checks on all ten mapped ELFs confirmed AArch64, 16 KiB-compatible LOAD segments, and no missing non-system dependencies. The data bootstrap included 564 Python source files in `python314.zip` and passed the repository verifier.

An offline debug build with `-PtermuxPayloadDir` succeeded and passed ZIP integrity checks. Both bootstrap assets matched their input bytes. Some APK ELF bytes differed from staging due to Gradle's debug-symbol stripping, confirmed by comparing the merge and strip intermediates for `libpython_ext__ssl.so`. Comparing each of the ten packaged ELFs against its staged input confirmed unchanged architecture, ELF type, interpreter where present, dependency names, SONAMEs, search paths, and LOAD alignment. This APK inspection did not test Android execution.

A follow-up ran `PackagedPythonIntegrationTest.apkRuntimeInstallsAndExecutesScript` with the same experimental Termux payload on an ARM64 Android 15 (API 35) emulator. The report recorded one test, zero failures, zero errors, and zero skips. The app's normal loader installed the bootstrap from APK assets, launched the interpreter from the native-library directory, and obtained the expected JSON output. The emulator was shut down after the run. This only verifies startup and execution of the JSON script.

The native extension tests initially failed with `ModuleNotFoundError` for `_ssl`, `_sqlite3`, and `zlib`. The runner now maps fixed module names to the matching libraries in the APK native-library directory. SSL additionally required `_socket`, `_struct`, and `binascii` from the same Python package. The experimental build removes their Termux RUNPATH and rewrites `binascii`'s `libz.so.1` dependency to `libtermux_z.so`.

With that payload, `PackagedPythonIntegrationTest` passed all four tests on the ARM64 Android 15 emulator with zero failures or skips: JSON startup, TLS client context initialization, SQLite `SELECT 42`, and zlib compression/decompression. TLS network connections and document conversions were outside this test run.

A subsequent DOCX test reproduced a missing `math` module in that payload. The DOCX trial added `math` and `pyexpat` from the same Python package and mapped the cached ARM64 `libexpat` 2.11.0 library to `libtermux_expat.so`. The five packaged-runtime tests then passed on ARM64 Android 15 with no failures or skips. The new test ran the built-in converter through the document adapter and verified Chinese text, the original embedded PNG bytes, and cleanup after closing the preview. This run covered the adapter without exercising the input screen's file picker.

The PDF regression first returned `DocxPreviewException: CONVERSION_FAILED` with the DOCX-only payload. The experimental PDF payload adds `pypdf==7.1.0` and its distribution metadata under `lib/python3/site-packages/`. It also maps `_bisect`, `_blake2`, `_md5`, `_posixsubprocess`, `_random`, `_sha1`, `_sha2`, `_sha3`, `select`, and `unicodedata` from the same Termux ARM64 Python package with their Termux RUNPATH removed. The bootstrap verifier passed. On the ARM64 Android 15 emulator, `PackagedPythonIntegrationTest` passed all six tests with zero failures or skips. The PDF test used the production `AppGraph.documentAdapter` entry point and asserted the order of both pages, Markdown escaping, and preview workspace cleanup.

The XLSX regression first returned `DocxPreviewException: CONVERSION_FAILED` with the PDF payload. The experimental XLSX payload adds `openpyxl==3.1.5`, `et_xmlfile==2.0.0`, and `defusedxml==0.7.1` under `lib/python3/site-packages/` and maps `_csv`, `_decimal`, and `array` from the same Termux ARM64 Python package. The bootstrap verifier passed. On the ARM64 Android 15 emulator, `PackagedPythonIntegrationTest` passed all seven tests with zero failures or skips. The XLSX test used `AppGraph.documentAdapter` and verified sheet order, date value, merged cell handling, Markdown escaping, and cleanup. Physical-device verification remains pending. A subsequent ARM64 API 35 emulator run reported `getconf PAGE_SIZE` of `16384` and passed 28 instrumented cases with zero skips: eight packaged Python cases and 20 tool repository cases. The first run surfaced a stale PDF test expectation for separate page headings. The rerun checks the page-range heading together with the ordered individual page texts. Inspection of this ZIP confirms the three XLSX modules are present as source files. Their distribution metadata and license texts are absent, and the embedded manifest covers only the launcher and standard-library archive. The release inventory still needs to trace every bundled Python and native dependency to its pinned source and include the required notices.
