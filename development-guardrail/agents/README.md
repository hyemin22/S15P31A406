# agents

템플릿에 들어가는 AI 안내 파일과 Git Hook의 원본입니다. 규칙 문장은 넣지 않습니다. 규칙의 원본은 [`policies/`](../policies/README.md)이고 AI는 MCP 도구 `get_rules`로 받습니다(10.22 결정). 스킬은 여기에 두지 않고 [GSCode 플러그인](../plugins/README.md)에 둡니다.

```text
agents/
├── AGENTS.md     # Codex가 읽는 안내 (코드를 쓰기 전에 get_rules를 부르라는 안내)
├── CLAUDE.md     # Claude Code가 읽는 안내 (@AGENTS.md를 불러옴)
└── hooks/        # Git Hook (commit 전 비밀정보 검사)
```

설계는 [AI 가드레일](../../docs/wiki/02-architecture/guardrail-design.md#ai-가드레일-agents)에 있습니다.

상태: 뼈대 (아직 파일 없음)
