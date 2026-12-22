# 개발 환경 및 빌드 가이드

[README](README.md) · [기여 가이드](CONTRIBUTING.md) · [행동 강령](CODE_OF_CONDUCT.md) · [보안 정책](SECURITY.md)

이 문서는 새 개발 환경에서 저장소를 가져와 작업하는 방법을 안내합니다. 현재 저장소 설정과 CI에서 실제 사용하는 도구 체인을 기록합니다. Gradle 설정이나 CI가 바뀌면 이 문서도 함께 수정하세요. 제품 방향과 기능 우선순위는 GitHub Issues를 기준으로 합니다.

## 1. 현재 빌드 기준

저장소 설정을 기준으로 Android 주 프로젝트에서 사용하는 도구는 다음과 같습니다.

| 항목 | 현재 요구 사항 |
| --- | --- |
| JDK | 21 (`.github/workflows/android-ci.yml`과 일치) |
| Gradle | Wrapper 9.6.0 (`gradle/wrapper/gradle-wrapper.properties`에서 고정) |
| Android Gradle Plugin | 9.4.1 (`gradle/libs.versions.toml`에서 고정) |
| Android SDK Platform | API 37 (`compileSdk` / `targetSdk`) |
| Android NDK | 27.2.12479018 (`app/build.gradle.kts`에서 고정) |
| CMake | 3.22.1 (`app/build.gradle.kts`에서 고정) |
| Python 3 | 저장소의 일부 패키징/검사 테스트를 실행할 때 필요합니다. Android APK를 빌드하는 데 필요한 런타임 의존성은 아닙니다. |

앱의 `minSdk`는 26입니다. 위 버전은 현재 소스 코드에 필요한 값이며 향후 도구 버전을 보장하지 않습니다. Android Studio의 SDK Manager로 해당 SDK Platform, NDK, CMake를 설치하는 것을 권장합니다. 빌드 오류를 피하려고 `compileSdk`, `targetSdk`, NDK 또는 Gradle 버전을 임의로 낮추지 마세요.

일반 Debug 빌드에는 휴대전화나 에뮬레이터 연결, Docker, Termux payload, 로컬 모델 가중치, API Key가 필요하지 않습니다. `localllm`은 선택 사항인 로컬 모델 모듈입니다. 일반 빌드를 위해 모델 가중치를 다운로드하거나 복사하지 마세요.

## 2. 소스 가져오기와 로컬 설정

```bash
git clone https://github.com/LiuChip/Notify.git
cd Notify
git status --short --branch
```

기존 개발 브랜치에서 작업을 이어 가려면 먼저 브랜치와 작업 디렉터리 상태를 확인한 다음 GitHub Issue의 안내에 따라 브랜치를 전환하거나 생성하세요. 다른 기기의 캐시 디렉터리, SDK, 에뮬레이터 이미지, 개인 임시 인계 파일을 저장소로 복사하지 마세요.

처음 빌드하기 전에 Git, JDK 21, Android SDK Platform API 37, NDK 27.2.12479018, CMake 3.22.1을 설치합니다. Android Studio로 설치하거나 이미 있는 Android SDK를 사용할 수 있습니다. Gradle Wrapper는 저장소 설정에 따라 Gradle 9.6.0과 Maven 의존성을 다운로드합니다. 처음 빌드할 때는 네트워크 연결과 추가 디스크 공간이 필요합니다.

Android Gradle Plugin과 빌드 도구는 SDK Manager 또는 Android Studio에서 Android SDK를 찾습니다. IDE가 SDK 경로를 기록하지 않았다면 저장소 루트에 컴퓨터에서만 사용하는 `local.properties`를 만들 수 있습니다. 이 파일은 Git에서 제외됩니다.

```properties
sdk.dir=/本机/Android/Sdk
```

위 경로는 형식 예시입니다. 현재 기기의 실제 경로로 바꾸세요. `local.properties`를 커밋하지 마세요.

## 3. 자주 사용하는 빌드와 검사

저장소 루트에서 실행합니다.

```bash
# Java/Gradle 실행 환경 확인
java -version
./gradlew --version

# 변경의 영향을 받는 Kotlin/JVM 테스트
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'

# Android 정적 검사
./gradlew :app:lintDebug

# Debug APK
./gradlew :app:assembleDebug

# Release APK와 AAB (각각 100 MB 한도 검사)
./gradlew :app:assembleRelease :app:bundleRelease
```

`dev` 또는 `master` 브랜치로 푸시하거나 PR을 열면 CI가 위 검사를 실행하고 Debug 및 미서명 Release APK를 스캔합니다. 컴퓨터에 Python 3가 설치되어 있으면 다음 경량 검사도 재현할 수 있습니다.

```bash
python3 -B -m unittest discover -s tools/termux -p 'test_packaging.py'
python3 -B -m unittest discover -s tools -p 'test_check_no_bundled_ocr.py'
python3 tools/check_no_bundled_ocr.py app/build/outputs/apk/debug/app-debug.apk
python3 tools/check_no_bundled_ocr.py app/build/outputs/apk/release/app-release-unsigned.apk
```

서명된 APK를 검사할 때는 위 Release 스캔 경로를 실제 APK 경로로 바꾸세요. 실패 시 전체 명령과 민감 정보를 제거한 오류를 기록하세요. 로컬 경로, 알림, Key, 사용자 데이터가 포함된 로그를 공개 저장소에 올리지 마세요.

Debug APK는 보통 `app/build/outputs/apk/debug/app-debug.apk`에 생성됩니다. 개인 테스트 기기에 설치하는 것은 선택 사항이며, 개발자가 기기를 명확히 지정하고 설치 패키지의 앱 ID가 예상과 맞는지 확인해야 합니다. 에뮬레이터 및 자동화 테스트는 알림 권한, 백그라운드 제한, 시스템 설정 이동, 재시작 복구, 제조사 배터리 절약 정책에 대한 실제 기기 검증을 대신할 수 없습니다. 실행하지 않은 항목은 “미검증”으로 표시하세요.

## 4. Release 서명

Release 서명은 일반 Debug 빌드의 선행 조건이 아닙니다. 빌드 스크립트는 로컬 `local.properties`에 필요한 전체 설정이 있을 때만 Release 서명 구성을 만듭니다. 그렇지 않으면 생성된 Release 산출물을 바로 배포할 수 있는 정식 서명 패키지로 간주하면 안 됩니다. 현재 사용하는 설정 키는 다음과 같습니다.

- `RELEASE_STORE_FILE`
- `RELEASE_STORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`

서명 파일과 비밀번호는 안전한 로컬 설정 또는 보호된 CI Secret으로만 전달해야 합니다. Key, 서명 파일, API Key, 비공개 엔드포인트를 소스, Issue, 로그, 테스트 데이터, 스크린샷에 넣지 마세요. 이 가이드의 예시 경로를 실제 설정에 그대로 사용하지 마세요.

## 5. 선택 사항인 Termux/CPython payload

일반 `assembleDebug` 빌드에는 `termuxPayloadDir`가 필요하지 않습니다. CPython 런타임 payload를 포함하는 특정 변형을 검증하거나 빌드하려는 경우에만 별도로 검증된 payload를 준비하고, `app/build.gradle.kts`가 요구하는 다음 파일을 제공하세요.

- `bootstrap-arm64-v8a.zip`
- `bootstrap-arm64-v8a.zip.sha256`
- `jniLibs/arm64-v8a/libpython3.so`

그런 다음 로컬 Gradle 속성 `-PtermuxPayloadDir=<payload目录>`로 위치를 지정합니다. payload는 관련 Issue나 도구 설명에 따라 소스에서 빌드하거나 안전하게 가져오세요. 런타임 payload, Docker 이미지, 빌드 캐시, 실험 디렉터리를 일반 소스 커밋에 넣지 마세요. `task33CpythonSpike`와 `task33NativeLauncherSpike`는 실험용 스위치이며 일상적인 개발/릴리스 과정에는 포함되지 않습니다.

## 6. 실제 기기 인수 검증 범위

변경 사항이 기기 동작에 영향을 줄 때만 기기 인수 검증이 필요합니다. 다음 수준을 구분하세요.

- **자동화/단위 테스트**: 순수 로직, Repository, 프로토콜, 상태 머신
- **에뮬레이터 검증**: 화면 레이아웃, 일반 상호 작용, 권한 흐름, 재현 가능한 시나리오
- **실제 기기 검증**: 실제 알림 출처, 알림 접근 권한, 백그라운드 유지/중지, 앱 재시작, 알림 발생, 제조사별 시스템 동작

실제 기기에 연결하거나 앱을 설치/삭제하고, 앱 데이터를 지우거나 시스템 설정을 바꾸기 전에 대상 기기와 작업 범위를 확인하세요. 기본적으로 root를 사용하지 마세요. 사용자 파일이나 관련 없는 앱 데이터를 지우지 마세요. 절전 제외 목록, 잠금 화면, 네트워크, 권한, 기타 환경 조건이 결과에 영향을 미쳤는지 기록하되 민감한 내용은 기록하지 마세요.

## 7. 산출물, 캐시, 데이터 관리

다음 항목은 로컬 전용 또는 생성 데이터이므로 커밋하지 마세요.

- `local.properties`, 서명 자료, API Key, 엔드포인트 인증 정보
- Android SDK/NDK, 에뮬레이터 이미지, Gradle/Maven 캐시
- `build/`, `.gradle/`, `.cxx/`, `.externalNativeBuild/`, APK/AAB, 테스트 보고서
- 기기 로그, 알림/첨부 샘플, 테스트 스크린샷, 사용자 데이터베이스

빌드 산출물과 캐시는 보통 저장소에서 Git이 무시하는 디렉터리나 사용자 디렉터리에 있습니다. 디스크가 부족하면 먼저 실제 사용량을 확인한 뒤 Android Studio/SDK Manager, Gradle 또는 운영체제의 관리 기능을 사용해 정리하세요. 범위가 불명확한 일괄 삭제를 실행하거나 사용자 데이터를 캐시로 오인하지 마세요. 캐시 정리는 소스 코드나 테스트 결론을 바꾸지 않습니다.

## 8. Notify 앱 식별자와 데이터 이전

제품 표시 이름은 `Notify`, Android `applicationId`는 `com.github.liuchip.notify`입니다. Kotlin `namespace`와 소스 패키지는 `com.example.qqaihelper`로 유지하며, 필요하지 않은 디렉터리 단위 이동은 하지 않습니다. 저장소 주소는 `https://github.com/LiuChip/Notify`입니다.

이전 앱과 새 앱의 `applicationId`가 다르므로 Android는 이전 앱 데이터를 자동으로 이어서 사용하지 않습니다. 이전 앱에서 백업을 내보내 새 앱에서 가져온 뒤 일정, 할 일, 초안, 프로필, 대화, 첨부 파일을 확인하세요. 검증을 마칠 때까지 이전 앱 설치를 유지하세요. API Key, 엔드포인트 비밀 정보, 제3자 권한은 새 앱에서 별도로 설정하거나 검토해야 합니다. 자세한 제약은 [Issue #35](https://github.com/LiuChip/Notify/issues/35)를 참고하세요.

## 9. 선택 테스트와 인수 검증

일반 개발에서는 변경의 영향을 받는 테스트 클래스만 실행합니다. 예시는 다음과 같습니다.

```powershell
./gradlew.bat :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew.bat :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.NotificationProcessingStoreTest'
./gradlew.bat :localllm:testDebugUnitTest --tests 'com.example.qqaihelper.localllm.PluginManagerStorageBudgetTest'
```

전체 인수 단계와 Release 기준은 [인수 테스트 매트릭스](../../../docs/ACCEPTANCE-MATRIX.md)를 참고하세요. 유지 관리자가 사용할 준비가 된 기기를 지정한 뒤 실제 기기 테스트를 진행하고, 기기를 자동 열거해 대상을 선택하지 마세요. 실제 실행하지 않은 기기 테스트는 계속 미검증 상태로 기록해야 합니다.
