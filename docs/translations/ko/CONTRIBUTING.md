# 기여하기

[README](README.md) · [개발 가이드](DEVELOPMENT.md) · [보안](SECURITY.md)

버그 제보, 기능 제안, 문서 수정, 코드 기여를 환영합니다.

## 먼저 Issue 확인

새 Issue를 만들기 전에 [기존 Issue](https://github.com/LiuChip/Notify/issues)를 검색하세요. 버그 또는 기능 템플릿을 사용하고, 큰 변경은 목표, 제외 범위, 위험, 인수 기준을 명확히 적습니다.

제품 요구 사항과 우선순위는 Issue를 기준으로 합니다. 임시 계획, 기기 로그와 스크린샷, 로컬 경로, 개인 인계 메모를 커밋하지 마세요. 장기적으로 유용한 결론만 공개 문서에 반영하세요.

## 개발 검사

[개발 가이드](DEVELOPMENT.md)의 버전과 설정을 사용하세요. 일반 작업에서는 변경에 관련된 테스트를 실행합니다.

```bash
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

Python, 도구, 문서, 알림, 권한, 로컬 모델에 영향을 주는 변경은 빌드 옵션, 테스트 결과, 실제 기기 사용 여부, 남은 검증 항목을 보고하세요.

## 코드와 저장소 관리

- 가능한 한 전체 앱 그래프 없이 테스트할 수 있는 비즈니스 로직을 유지합니다.
- UI에서 데이터베이스 Repository나 도구 실행기를 직접 생성하지 않습니다.
- Agent 도구를 실행하기 전에 앱이 권한, 인수, 부작용을 다시 확인합니다.
- 네트워크 요청, 파일 입력, Python 출력, 저장 공간에 한계를 둡니다.
- 스키마가 바뀌면 데이터 이전과 실패 복구를 함께 고려합니다.
- 로컬 설정, 서명 정보, API Key, 모델 가중치, SDK, 빌드 산출물, 기기 로그, 사용자 데이터, 임시 인수 증거를 커밋하지 않습니다.

Pull Request에는 관련 Issue, 변경 범위, 테스트 명령과 결과, 데이터 및 권한 영향, 완료하지 못한 인수 항목을 적습니다. 에뮬레이터 통과를 실제 기기 통과로 보고하지 마세요.
