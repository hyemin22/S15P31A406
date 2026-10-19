# agents

템플릿에 들어가는 AI 규칙과 Git Hook의 원본입니다. 스킬은 여기에 두지 않고 [GSCode 플러그인](../plugins/README.md)에 둡니다.

```text
agents/
├── AGENTS.md     # Codex가 읽는 규칙 (공통 진입점, 50~80줄)
├── CLAUDE.md     # Claude Code가 읽는 규칙 (@AGENTS.md를 불러옴)
└── hooks/        # Git Hook (commit 전 비밀정보 검사)
```

설계는 [AI 가드레일](../../docs/wiki/02-architecture/guardrail-design.md#ai-가드레일-agents)에 있습니다.

상태: 뼈대 (아직 파일 없음)
