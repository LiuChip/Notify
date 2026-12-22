# 기여 가이드

[README](README.md) · [개발 가이드](DEVELOPMENT.md) · [행동 강령](CODE_OF_CONDUCT.md) · [보안 정책](SECURITY.md)

`Notify`에 관심을 가져 주셔서 감사합니다. 버그 제보, 기능 제안, 문서 개선, 코드 기여를 환영합니다.

## 1. 먼저 Issue에서 시작하기

코드를 제출하기 전에 기존 [Issues](https://github.com/LiuChip/Notify/issues)를 검색하세요.

- 버그는 Bug 템플릿을 사용합니다.
- 새 기능은 Feature 템플릿을 사용합니다.
- 큰 리팩터링은 먼저 Issue를 만들고 목표, 제외 범위, 위험, 인수 기준을 명확히 작성합니다.
- 일회성 구현 계획, 기기 인수 기록, 임시 디버그 로그를 저장소에 바로 커밋하지 마세요.
- 계획이 사용자에게 지속적인 가치가 있다면 안정된 결론만 `README.md`, `SECURITY.md`, `CHANGELOG.md`에 정리합니다.

제품 요구 사항과 우선순위는 GitHub Issues를 따릅니다.

## 2. 개발 환경

Android Studio 또는 동등한 Android 도구 체인을 사용할 수 있습니다. 정확한 JDK, Android SDK, NDK, CMake 버전과 새 개발 환경에서의 빌드 절차는 [DEVELOPMENT.md](DEVELOPMENT.md)를 참고하세요. 실제 기기나 에뮬레이터는 인수 검증에만 사용하며 기기 데이터, ADB 로그, 에뮬레이터 이미지를 저장소로 복사하지 마세요.

`local.properties`, 서명 파일, API Key, 모델 Key, 사용자 데이터, 민감한 정보가 포함된 로그를 커밋하지 마세요. Release 서명 정보는 추적되지 않는 로컬 설정이나 CI Secret으로만 제공해야 합니다.

## 3. 자주 사용하는 검사

```bash
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

일반 개발에서는 변경에 영향을 받는 테스트만 실행하며 매번 전체 회귀 테스트를 시작할 필요는 없습니다. 인수 단계와 Release 기준은 [인수 테스트 매트릭스](../../../docs/ACCEPTANCE-MATRIX.md)를 참고하세요.

Release 빌드와 서명 규칙은 [DEVELOPMENT.md](DEVELOPMENT.md)를 참고하세요. 서명 설정이 없으면 산출물을 배포 가능한 정식 패키지로 간주하지 마세요.

로컬 모델, Python, 문서 파싱, 도구 패키지, 알림 백그라운드 동작을 변경했다면 Issue 또는 Pull Request에 다음 내용을 설명하세요.

- 사용한 빌드 매개변수
- 추가 로컬 payload의 필요 여부
- JVM/기기 테스트 결과
- 실제 기기 인수 검증 여부
- 아직 확인하지 못한 위험

## 4. 코드와 아키텍처 요구 사항

- Kotlin 공식 스타일을 따르고 순수 로직을 단위 테스트할 수 있도록 구성합니다.
- UI가 데이터베이스나 도구 실행 세부 사항을 직접 소유하지 않게 합니다.
- Agent 도구를 실행할 때 앱이 권한, 인수, 부작용을 다시 확인해야 합니다. 모델의 설명만 신뢰하지 마세요.
- 네트워크 요청, 파일 입력, Python 출력, 로그에 크기, 시간, 수명 제한을 둡니다.
- 영속 필드를 추가할 때 데이터 이전, 기존 데이터 호환성, 실패 시 롤백을 고려합니다.
- 한 화면의 문제를 고치려고 별도의 Repository, LLM 클라이언트, 도구 프로토콜을 복제하지 마세요.
- 시스템 프롬프트에 Key, 엔드포인트, 기기 경로 또는 기타 기밀을 넣지 마세요.

## 5. 문서와 저장소 관리

저장소에는 안정적이고 재사용할 수 있는 공개 문서만 유지합니다.

- `README.md`에서는 프로젝트 범위, 사용법, 데이터 이전 및 빌드 절차를 설명하고 언어와 문서 색인을 제공합니다.
- 주요 문서를 수정하면 [`docs/translations/`](../README.md)에 있는 네 가지 번역본도 확인하고 내용을 맞춰 주세요.
- `SECURITY.md`: 보안 경계와 취약점 보고
- `CONTRIBUTING.md`: 협업 규칙
- `DEVELOPMENT.md`: 개발 환경과 빌드 가이드
- `CHANGELOG.md`: 사용자를 위한 버전별 변경 사항
- `docs/ACCEPTANCE-MATRIX.md`: 호스트, 에뮬레이터, 실제 기기, Release 인수 기준
- 라이선스, 행동 강령, Issue/PR 템플릿

다음 항목은 커밋하지 마세요.

- Android SDK, NDK, 에뮬레이터 이미지, Docker 이미지, Gradle 캐시
- `build/`, `.cxx/`, `.externalNativeBuild/`, APK/AAB, 테스트 보고서, 임시 스크린샷
- ADB/Logcat 출력, 실제 기기 정보, 사용자 첨부 파일, 전체 API 요청
- 호스트 절대 경로, 일회성 인계 문서, 오래된 Plan, 배치 인수 증거, 개인 작업 메모

로컬 데이터를 정리할 때는 Android Studio/SDK Manager, Docker의 정리 기능, 운영체제 휴지통을 우선 사용하세요. 정리 대상인 개인 경로와 기기 데이터를 문서나 커밋 기록에 작성하지 마세요.

## 6. Commit과 Pull Request

Commit 메시지에는 작업 과정이 아니라 결과를 설명합니다. 예를 들면 다음과 같습니다.

```text
fix(agent): persist tool result before rendering final answer
docs: clarify local build artifacts and security boundaries
refactor(schedule): introduce unified organized item model
```

Pull Request에는 최소한 다음 내용을 포함하세요.

- 변경 목적과 관련 Issue
- 영향 범위와 알려진 제외 범위
- 테스트 명령과 결과
- 데이터베이스, 권한, 네트워크, 호환성에 미치는 영향
- 인수 검증이 남아 있다면 해당 항목. 에뮬레이터 통과를 실제 기기 통과라고 표시하지 마세요.

## 7. 보안 문제

공개 Issue, PR, 로그에 API Key, 개인 데이터, 악용 가능한 세부 정보를 올리지 마세요. 보고 절차는 [SECURITY.md](SECURITY.md)를 따르세요.
