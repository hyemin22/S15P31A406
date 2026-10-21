# GSCode 플러그인

Claude Code와 Codex에서 GSCode 플랫폼을 쓰게 해 주는 플러그인입니다.

| 들어 있는 것 | 하는 일 |
| --- | --- |
| 기획 스킬 `gscode-plan` (MVP, 플랫폼 연동 전 Mock으로만 검증 — [테스트](../../tests/gscode-plan/README.md)) | 아이디어를 기획서(`PLAN.md`)와 매니페스트(`gscode.yaml`)로 정리하고, 원하면 프로젝트를 만듭니다. |
| 배포 스킬 `gscode-deploy` (작성 예정) | 로컬 검사를 돌리고 개발(확인용) 배포를 요청하며, 실패하면 사유를 받아 고치게 돕습니다. |
| GSCode MCP 연결 | 비슷한 앱 검색, 프로젝트 생성, 배포 요청 같은 플랫폼 기능을 AI 도구에서 부릅니다. |

## 설치 전에 준비할 것

포털 「내 설정 > AI 도구 연결」에서 연결 키를 발급받습니다. 키는 창을 닫으면 다시 볼 수 없으므로, 설치를 마칠 때까지 창을 닫지 않습니다.

## Claude Code에 설치

포털에서 내려받은 `plugins` 폴더의 압축을 풀고, 그 폴더 경로로 아래 명령을 실행합니다.

```bash
claude plugin marketplace add <압축을 푼 plugins 폴더>
```

```bash
claude plugin install gscode@gscode
```

셸에서 설치하면 연결 키를 묻지 않습니다. 설치가 끝나면 Claude Code를 실행하고 아래 명령으로 설정 화면을 엽니다.

```text
/plugin configure gscode@gscode
```

서버 주소는 기본값을 그대로 두고, 연결 키에 발급받은 키를 넣습니다. 연결 키는 Claude Code가 안전한 저장소에 보관합니다. `--config` 옵션으로 키를 명령에 직접 넣으면 셸 기록에 남으므로 쓰지 않습니다.

## Codex에 설치

```bash
codex plugin marketplace add <압축을 푼 plugins 폴더>
```

그다음 `codex`를 실행해 `/plugins`에서 GSCode를 설치하고, 새 세션을 시작합니다. 연결할 때 연결 키를 묻습니다.

## 연결 키를 바꿀 때

연결 키는 최대 90일 동안 쓸 수 있습니다. 만료되면 포털에서 새 키를 발급받아 플러그인 설정에서 바꿉니다. 키를 대화창에 붙여 넣지 않습니다.
