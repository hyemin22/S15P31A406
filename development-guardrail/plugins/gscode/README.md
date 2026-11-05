# GSCode 플러그인

Claude Code와 Codex에서 GSCode 플랫폼을 쓰게 해 주는 플러그인입니다.

| 들어 있는 것 | 하는 일 |
| --- | --- |
| 기획 스킬 `gscode-plan` (MVP — [문서](../../tests/gscode-plan/README.md)) | 아이디어를 기획서(`PLAN.md`)로 정리하고, 원하면 프로젝트를 만듭니다. 매니페스트(`gscode.yaml`)는 플랫폼이 템플릿으로 만들고, 쓰는 데이터(`data`)는 개발하면서 채웁니다. |
| 배포 스킬 `gscode-deploy` (초안 — [확인 목록](../../tests/gscode-deploy/README.md)) | 로컬 검사를 돌리고, 동의를 받아 올린 뒤 확인용 배포를 요청해 결과까지 알려 줍니다. 실패하면 원인을 설명하고 고치게 돕고, "운영에 올려 줘"라고 하면 바뀐 내용과 사용 데이터를 정리해 동의를 받아 공개 요청을 보냅니다. |
| GSCode MCP 연결 | 비슷한 앱 검색, 프로젝트 생성, 배포 요청 같은 플랫폼 기능을 AI 도구에서 부릅니다. |
| 문의 스킬 `gscode-inquiry` ([스킬](skills/gscode-inquiry/SKILL.md), [확인 목록](../../tests/gscode-inquiry/README.md)) | 관리자 개입이 필요한 오류·미해결 정책 질문을 분류하고, 필요한 사실만 요약해 전송 동의를 받습니다. 문의 MCP·게시판은 별도 구현 대상이며, 실제 기능이 없으면 초안만 제공합니다. |

## Windows 시작 도우미

포털에서 Codex 또는 Claude Code를 선택하고 시작 도우미 ZIP을 받습니다. 각각 Install-GSCode-Codex.cmd / Install-GSCode-Claude.cmd를 실행하면 없는 AI 앱·CLI·Git을 준비하고 플러그인·MCP를 등록합니다. 포털에서 도구별로 다른 ZIP을 받으며 Docker 준비도 다운로드 전에 선택합니다. 실행 후 도구 선택 창은 없습니다. 로그인·설치·연결 동의는 사용자가 직접 진행합니다. [전체 안내](../../../docs/wiki/03-conventions/start-launcher.md).

Claude 경로는 gscode-start-claude라는 별도 marketplace·MCP와 실행기를 사용하고 Codex를 설치하거나 Codex 인증·설정을 사용하지 않습니다. 아래 직접 설치 방법도 계속 지원합니다.

## 연결 방식

### 복수 선택용 로컬 MCP (0.5.16)

Windows 플러그인에 `gscode-choice` stdio MCP를 함께 배포합니다. Windows PowerShell 5.1을 사용하므로 Python·Node·추가 패키지 설치가 필요 없습니다. `mcp.json`은 `${PLUGIN_ROOT}`, Claude용 `.mcp.json`은 `${CLAUDE_PLUGIN_ROOT}` 기준으로 동봉된 `mcp/choice-server.ps1`을 실행합니다. 시작 도우미 업데이트 후 플러그인을 다시 로드해야 새 도구가 보이며, 기존 채팅에서 안 보이면 앱을 재실행합니다.

`select_multiple(question, options)`은 호스트의 입력 폼을 요청하고 `status`와 `selectedIds`를 반환합니다. 웹페이지·HTTP 서버·파일 저장·플랫폼 요청은 만들지 않습니다. 실제 공개·배포·문의 제출 동의는 기존 절차를 유지합니다. 미지원 호스트는 스킬의 채팅 누적 선택을 사용합니다. Windows 이외 환경의 로컬 MCP 실행은 지원하지 않습니다.

검증: `python development-guardrail/tests/gscode-plan/test_choice_mcp.py` (개발자 테스트만 Python 필요).

플랫폼 연결 설정에는 서버 주소만 들어 있고 연결 키는 없습니다. 처음 플랫폼 기능을 쓰면 AI 도구가 브라우저를 열고, 배포 포털의 「AI 도구 연결」 화면에서 동의하면 연결됩니다([ADR 0020](../../../docs/wiki/02-architecture/adr/0020-mcp-oauth-browser-consent.md)). 토큰은 AI 도구가 스스로 보관하고 갱신하므로 복사하거나 붙여 넣지 않습니다.

- 7일 동안 쓰지 않으면 연결이 정리됩니다. 그다음 쓸 때 브라우저 동의를 한 번 더 합니다.
- 연결된 도구는 포털 「내 설정 > AI 도구 연결」에서 보고 끊을 수 있습니다.

## Claude Code에 설치

포털에서 내려받은 `plugins` 폴더의 압축을 풀고, 그 폴더 경로로 아래 명령을 실행합니다.

```bash
claude plugin marketplace add <압축을 푼 plugins 폴더>
```

```bash
claude plugin install gscode@gscode
```

서버 주소는 기본값을 그대로 둡니다. Claude Code에서 `/mcp`를 열어 `gscode`를 고르고 인증(Authenticate)하면 브라우저가 열립니다. 플랫폼 기능을 처음 부를 때 Claude Code가 먼저 연결을 권하기도 합니다.

## Codex에 설치

```bash
codex plugin marketplace add <압축을 푼 plugins 폴더>
```

그다음 `codex`를 실행해 `/plugins`에서 GSCode를 설치하고, 아래 명령으로 연결합니다. 브라우저가 열리면 동의합니다.

```bash
codex mcp login gscode
```
