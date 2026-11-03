# agents

AI 안내 파일과 Git Hook의 설계를 두는 곳입니다. 규칙 문장은 넣지 않습니다. 규칙의 원본은 [`policies/`](../policies/README.md)이고 master에 병합되면 CI가 플랫폼에 올리며, AI는 MCP 도구 `get_rules`로 받습니다(10.22 결정). 스킬은 여기에 두지 않고 [GSCode 플러그인](../plugins/README.md)에 둡니다.

| 파일 | 실제 위치 | 내용 |
| --- | --- | --- |
| `AGENTS.md` | 각 템플릿 루트 ([`frontend`](../templates/frontend/AGENTS.md), [`fullstack`](../templates/fullstack/AGENTS.md)) | Codex가 읽는 안내. 코드를 고치기 전에 `get_rules`를 부르라는 안내, 조회 실패와 차단 규칙에 막혔을 때 할 일, 사용자에게 보이는 글의 언어 |
| `CLAUDE.md` | 각 템플릿 루트 | Claude Code가 읽는 안내. `@AGENTS.md`를 불러오고 Claude Code에만 필요한 내용만 더함 |
| `hooks/` | 템플릿 `.githooks/` (아직 없음, #37) | commit 전 비밀정보 검사 |

템플릿 저장소 동기화(`templates/sync-template.sh`)는 템플릿 폴더만 옮기므로, 두 안내 파일은 이 폴더에 따로 두지 않고 템플릿마다 둡니다. 두 템플릿의 안내는 `projectType`과 폴더 설명만 다릅니다.

설계는 [AI 가드레일](../../docs/wiki/02-architecture/guardrail-design.md#ai-가드레일-agents)에 있습니다.
