# templates

사용자가 프로젝트를 만들 때 Fork하는 템플릿 저장소의 원본입니다. 앱 형태마다 하나씩 둡니다.

```text
templates/
├── frontend/     # 프론트엔드 전용 앱 (Vue 3 + TypeScript, Nginx)
└── fullstack/    # 프론트엔드 + 백엔드 앱
    ├── frontend/
    └── backend/  # Spring Boot + Kotlin
```

템플릿에는 `agents/`의 AI 규칙과 Git Hook, `checks/`의 검사 사본이 함께 들어갑니다. 템플릿으로 만든 프로젝트 구조는 [사용자 프로젝트 구조](../../docs/wiki/02-architecture/guardrail-design.md#사용자-프로젝트-구조)에 있습니다.

상태: 뼈대 (아직 파일 없음)
