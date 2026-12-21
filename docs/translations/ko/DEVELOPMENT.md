# 개발 가이드

[README](README.md) · [기여하기](CONTRIBUTING.md) · [보안](SECURITY.md)

이 문서는 현재 저장소 도구 체인을 설명합니다. 제품 요구 사항과 우선순위는 GitHub Issue를 기준으로 합니다.

## 도구 체인

| 구성 요소 | 버전 |
| --- | --- |
| JDK | 21 |
| Gradle Wrapper | 9.6.0 |
| Android Gradle Plugin | 9.4.1 |
| Android SDK | API 37, minSdk 26 |
| Android NDK | 27.2.12479018 |
| CMake | 3.22.1 |

Notify 저장소를 복제하고 편집하기 전에 브랜치와 작업 트리를 확인하세요.

```bash
git clone https://github.com/LiuChip/Notify.git
cd Notify
git status --short --branch
```

`local.properties`는 컴퓨터별 설정이며 Git에서 제외됩니다. SDK 경로, 서명 파일, API Key, 엔드포인트 비밀 정보를 커밋하지 마세요.

## 빌드 및 테스트

```bash
./gradlew --version
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease :app:bundleRelease
```

일반 개발에서는 변경에 영향을 받는 테스트만 실행합니다. 더 넓은 회귀 테스트는 릴리스 단위 작업 완료, 필요한 통합 확인, 명시적 요청에 따라 실행합니다. 테스트 단계와 릴리스 기준은 [인수 테스트 매트릭스](../../../docs/ACCEPTANCE-MATRIX.md)를 참고하세요.

로컬 Release 빌드에 서명은 필수가 아닙니다. 서명 정보는 보호된 로컬 설정이나 CI Secret에 저장하세요.

각 Release APK와 AAB는 100,000,000바이트 이하여야 합니다. 앱, 모델, 데이터베이스, 첨부 파일, 런타임, 캐시의 총 저장 용량은 300,000,000바이트를 넘을 수 없습니다. 사용자 도구 패키지와 전용 종속성은 별도로 측정합니다.

실제 기기 검사는 사용자가 지정한 에뮬레이터나 기기에서 진행합니다. 대상을 고르기 위해 기기를 자동 열거하지 마세요. 에뮬레이터 결과로 제조사별 백그라운드 동작을 입증할 수 없습니다. 실행하지 않은 실제 기기 검사는 보류로 기록하세요.

## 앱 식별자 이전

표시 이름은 `Notify`, Android applicationId는 `com.github.liuchip.notify`입니다. Kotlin namespace는 `com.example.qqaihelper`를 유지합니다. 이전 applicationId의 데이터는 자동으로 이전되지 않습니다. 이전 앱에서 내보내고 새 앱에서 가져와 확인한 뒤, 검증이 끝날 때까지 이전 설치를 유지하세요. API Key, 엔드포인트 비밀 정보, 제3자 권한은 별도로 설정하거나 검토해야 합니다. [Issue #35](https://github.com/LiuChip/Notify/issues/35)를 참고하세요.
