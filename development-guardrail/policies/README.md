# policies

규칙 G-01~의 원본입니다. 사용자 프로젝트에는 복사하지 않고, Jenkins만 이 원본으로 판정합니다.

```text
policies/
├── common/       # 모든 프로젝트에 적용
├── frontend/     # 프론트엔드 코드에 적용
└── backend/      # 백엔드 코드에 적용
```

규칙 목록과 실패 메시지 형식은 [정책과 규칙](../../docs/wiki/02-architecture/guardrail-design.md#정책과-규칙)에 있습니다. 규칙 파일 형식(머리말에 ID, 적용 범위, 차단 등급을 적는 방식 등)은 아직 정하지 않았습니다.

상태: 뼈대 (아직 파일 없음)
