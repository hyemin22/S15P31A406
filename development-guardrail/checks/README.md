# checks

개발 단계 검사 코드입니다. 사본은 템플릿에 들어가 `npm run gscode:check`로 실행되고, 원본은 Jenkins가 공유 라이브러리로 가져와 실행합니다.

```text
checks/
├── structure/    # 표준 구조, 필수 파일, gscode.yaml
├── lint/         # ESLint, ktlint
├── build/        # 컴파일·빌드
└── secret/       # 비밀정보 (commit 전 Hook에서도 실행)
```

설계는 [검사](../../docs/wiki/02-architecture/guardrail-design.md#검사-checks)에 있습니다.

상태: 뼈대 (아직 파일 없음)
