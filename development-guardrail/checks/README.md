# checks

개발 단계 검사 코드입니다. Jenkins가 공유 라이브러리로 원본을 가져와 실행합니다. `structure/`·`secret/`처럼 플랫폼이 만든 탐지 코드는 탐지 방법이 드러나지 않도록 템플릿에 넣지 않고, `lint/`·`build/`처럼 공개 도구를 돌리는 부분만 템플릿에 들어가 `npm run gscode:check`로 실행됩니다(10.22 결정).

```text
checks/
├── structure/    # 표준 구조, 필수 파일, gscode.yaml
├── lint/         # ESLint, ktlint
├── build/        # 컴파일·빌드
└── secret/       # 비밀정보 (commit 전 Hook에서도 실행)
```

설계는 [검사](../../docs/wiki/02-architecture/guardrail-design.md#검사-checks)에 있습니다.

상태: 뼈대 (아직 파일 없음)
