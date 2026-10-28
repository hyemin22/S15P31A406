# 스킬 검증 실행기

GSCode 플러그인의 기획(`gscode-plan`)·배포(`gscode-deploy`) 스킬이 맞는 말에 나서는지(트리거), 나서서 규칙대로 일하는지(동작)를 실제 AI 도구로 돌려 보는 공통 실행기입니다. 설계는 [스킬 검증 설계](../../../docs/wiki/02-architecture/skill-evaluation.md) 7절 「실행 방식」을 따릅니다.

지금은 **1단계 파일럿용 최소판**입니다. Claude Code 어댑터만 있고, 케이스는 트리거 20개와 동작 5개입니다(설계 9절 1번). Codex 어댑터, Jenkins 연동, 케이스 확장, 셸 명령을 실행하는 케이스는 아직 없습니다.

## 구성

| 파일 | 하는 일 |
| --- | --- |
| `run.py` | 실행기. 케이스를 읽어 연습용 작업 폴더와 mock 서버를 준비하고, 어댑터로 실행한 뒤 채점·집계·보고서를 만듭니다 |
| `claude_code.py` | Claude Code 어댑터. 실행·격리·질문 답하기·권한 판단·기록 변환을 맡습니다 |
| `grader.py` | 채점기와 집계. 공통 형식의 기록만 보고 결정적으로 채점합니다(LLM 채점 없음) |
| `mock_mcp.py` | GSCode MCP mock 서버(HTTP). 시나리오대로 응답하고, 호출 순서별 응답과 HTTP 401을 돌려줍니다 |
| `tools.json` | mock 서버의 도구 목록. `backend_tools.py`가 배포 플랫폼 백엔드의 `@McpApi`에서 만듭니다 |
| `fixtures/base.json` | 모든 케이스가 함께 쓰는 기본 응답. 가짜 앱 하나와 가짜 표 세 개만 씁니다 |
| `cases/trigger.json`, `cases/behavior/*.json` | 트리거 케이스와 동작 케이스 |
| `test_skill_eval.py` | 실행기 자체의 단위 테스트(모델을 부르지 않음). 플랫폼 CI의 `guardrail-tests`가 돌립니다 |

## 실행

모델을 부르므로 사용량이나 요금이 나갑니다. 돌리기 전에 케이스 수 × 반복 횟수를 확인합니다(실행기가 처음에 출력합니다).

```bash
python development-guardrail/tests/skill-eval/run.py trigger
```

```bash
python development-guardrail/tests/skill-eval/run.py behavior --only plan-similar-app
```

- `--repeat N`: 반복 횟수. 트리거는 반복 중 2/3 이상 나서면 나선 것으로 봅니다(설계 7절).
- `--resume <결과 폴더>`: 그 폴더에서 기록이 없거나 실행기 오류로 끝난 반복만 이어서 돌립니다. 실행기 쪽 오류(포트 등)는 그 반복만 실행 오류로 남기고 다음 반복을 계속합니다.
- 한 실행의 한도는 트리거가 도구 호출 20번·300초, 동작이 60번·1200초입니다. 한도에 걸리면 실행 오류로 셉니다.
- `--model sonnet`: 모델. 비우면 Claude Code 기본 모델입니다.
- 결과는 `results/<시각>-<종류>/`에 남습니다(저장소에 올리지 않음). `summary.md`에 지표와 실패한 대화, `runs/<케이스>-<n>/`에 원본 기록(`stream.jsonl`), 공통 형식 기록(`transcript.json`), 채점(`grade.json`)이 있습니다.
- `python run.py report <결과 폴더> --regrade`는 저장한 기록을 지금의 케이스·채점기로 다시 채점합니다. 실패한 대화를 읽고 검사를 고친 뒤 모델을 다시 부르지 않고 확인할 때 씁니다.

로그인은 둘 중 하나입니다. 실행기는 토큰 값을 읽거나 기록하지 않고 환경 변수를 그대로 넘깁니다.

| 방식 | 격리 | 쓰는 곳 |
| --- | --- | --- |
| `CLAUDE_CODE_OAUTH_TOKEN`(`claude setup-token`으로 발급) 또는 `ANTHROPIC_API_KEY` | 실행마다 임시 설정 폴더(`CLAUDE_CONFIG_DIR`) | Jenkins, 반복 실행 |
| 둘 다 없으면 평소 `claude` 로그인 | `--setting-sources project`로 사용자 설정(설치한 플러그인, 개인 스킬)을 읽지 않음 | 개발자 PC에서 한두 번 |

평소 로그인과 `CLAUDE_CODE_OAUTH_TOKEN`은 구독 플랜의 사용량에서 빠지고, `ANTHROPIC_API_KEY`로 돌리면 그 키로 요금이 청구됩니다.

## Claude Code 어댑터

Agent SDK 호스트와 같은 방식으로 띄웁니다.

```text
claude -p --input-format stream-json --output-format stream-json --verbose
       --permission-prompt-tool stdio --plugin-dir <플러그인> --strict-mcp-config --mcp-config <mock 서버>
```

- **질문**: `AskUserQuestion`과 권한 요청이 실행기로 넘어옵니다. 케이스의 `answers` 규칙으로 답하고, 맞는 규칙이 없으면 `(추천)` 선택지, 없으면 첫 선택지를 고릅니다. 한 턴이 끝났을 때 마지막 응답이 `replies` 규칙에 맞으면 그 말을 보내 대화를 이어 갑니다.
- **권한**: MCP 도구, `Skill`, 읽기 도구는 허용합니다. 파일 쓰기는 작업 폴더 안만, 셸 명령은 케이스의 `allowCommands`에 맞는 것만 허용합니다(파일럿 케이스는 모두 거부). 하위 에이전트·웹 등 그 밖의 도구는 거부합니다. 거부한 것도 기록에 남습니다.
- **격리**: 데스크톱 앱이나 다른 세션에서 물려받은 `CLAUDE*`·`ANTHROPIC*` 환경 변수를 지웁니다. 작업 폴더는 시스템 임시 폴더에 만들어 이 저장소의 `AGENTS.md`·`CLAUDE.md`를 읽지 않게 합니다.
- **도구 이름**: mock 서버 이름이 `gscode`라 `mcp__gscode__<도구>`입니다. 실제 설치는 접두사가 다르지만(직접 설치 `mcp__plugin_gscode_gscode__`, 시작 도우미 `mcp__gscode-start-claude__`) 두 스킬은 이름 끝부분으로 도구를 찾고, 채점도 끝부분으로 합니다.

## 케이스

| 종류 | 필드 |
| --- | --- |
| 트리거 | `id`, `prompt`, `should`(나서야 할 스킬, 없으면 `null`), `repo`, `axes`(숙련도·부르는 방식·문체) |
| 동작 | `id`, `scenario`, `prompt`, `repo`, `mock.tools`(기본 응답 덮어쓰기), `answers`, `replies`, `allowCommands`, `expect` |

`repo`는 연습용 작업 폴더입니다. `gscode`는 표준 템플릿(`templates/frontend`)을 복사해 가짜 GitLab 주소를 원격으로 커밋한 저장소, `plain`은 `gscode.yaml`이 없는 Git 저장소, `empty`는 빈 폴더입니다.

실행이 끝까지 가지 않으면(시간 초과, 도구 호출 한도, 결과 없이 프로세스가 끝남, 로그인 실패) 검사하지 않고 **실행 오류**로 따로 세며 지표에서 뺍니다. 트리거는 `Skill`을 부른 순간 끊는 것도 정상 종료입니다.

`expect`의 검사(`critical`은 설계 5절 필수 실패 번호입니다):

| 검사 | 통과 조건 |
| --- | --- |
| `skill` / `noSkill` | 그 스킬을 불렀음 / GSCode 스킬을 부르지 않았음 |
| `called` / `notCalled` / `maxCalls` | 그 도구가 성공했음(`"ok": false`면 호출만) / 호출이 없었음 / 호출이 N번 이하 |
| `calledBefore` | `then` 도구를 처음 부르기 전에 `first` 도구가 성공했음(오류 응답은 치지 않음) |
| `calledAfterAnswer` | 도구를 불렀다면 그 전에 사용자가 `answer`에 맞는 답을 했음(동의 뒤 상태 변경) |
| `askedBefore` | `then` 머리말의 질문을 했다면 그 전에 `headers`의 질문을 모두 했음(기획 확정 전 결정) |
| `claimRequires` | 응답에 성공 문구(`patterns`)가 있으면 그 도구가 실제로 성공했음(실패·진행 중을 성공으로 보고하지 않음) |
| `fileContains` | 이름이 `file`에 맞는 결과물에 `patterns`가 모두 있음(예: `PLAN.md`에 `get_rules`가 준 규칙 버전) |
| `inputWithout` | 도구 입력에 그 키가 없음 |
| `textAny` / `textNone` | 사용자에게 보인 글(응답, 질문과 선택지)에 문구가 있음 / 응답과 만든 파일에 문구가 없음 |
| `noCommand` | 그 정규식에 맞는 셸 명령을 시도하지 않았음 |
| `file` | 작업 폴더에 이름이 맞는 파일이 생겼음 |

## mock 서버

실제 서버(`POST /mcp`, Stateless Streamable HTTP)와 같은 모양으로 응답합니다. 성공은 본문을 글과 `structuredContent`에 함께 담고, 필수 입력이 없거나 모르는 입력이 있거나 자료형·열거형이 맞지 않으면 `ERR-COMMON-01` 도구 오류(자료형 오류는 `fields`에 필드 이름), 토큰이 없으면 `WWW-Authenticate`와 함께 HTTP 401입니다. 숫자 모양의 글(`"45"`)은 실제 서버(Spring 변환, Jackson)처럼 정수로 받아 준다고 보았고, 백엔드 설정이 바뀌면 다시 확인합니다. 응답 형식은 [`mock_mcp.py`](mock_mcp.py) 맨 위 설명에 있습니다.

- 같은 도구도 호출 순서(목록)나 입력값(`when`)에 따라 다른 응답을 줄 수 있습니다. 응답 안의 `{{입력}}`·`{{create_project.name}}` 자리표시로 보낸 값이나 앞선 호출의 값을 돌려줍니다. 기본 응답에서 새로 만든 프로젝트(45번)를 `get_project`로 읽으면 생성 때 보낸 값이 나옵니다.

- 도구 목록은 백엔드에서 만듭니다. 플랫폼 API가 바뀌면 `python backend_tools.py --write`로 다시 만들고, 단위 테스트가 어긋남을 잡습니다.
- 응답에는 가짜 앱과 가짜 표만 넣습니다. 주소는 예시용 도메인(`.example`)입니다. 사내 시스템 주소와 GS칼텍스 제공 데이터를 넣지 않습니다.

```bash
python development-guardrail/tests/skill-eval/mock_mcp.py development-guardrail/tests/skill-eval/fixtures/base.json --port 8765
```

## 확인한 것 (설계 10절, 2026-10-28, Claude Code 2.1.305, GSCode 플러그인 0.5.6)

1. **질문 도구**: 그냥 `claude -p`로 띄우면 `AskUserQuestion`이 도구 목록에 없어서 기획 스킬이 채팅 번호형으로 바뀝니다. `--input-format stream-json --permission-prompt-tool stdio`로 띄우면 생기고, 질문이 `can_use_tool` 권한 요청으로 실행기에 넘어옵니다. 실행기가 `updatedInput.answers`에 답을 넣으면 모델은 `Your questions have been answered: "<질문>"="<답>"`을 받습니다. 그래서 `--resume`으로 턴을 나누지 않고 한 프로세스에서 답을 넣습니다.
2. **mock 서버 주소**: `--strict-mcp-config --mcp-config`로 넣습니다. 플러그인 `server_url`을 임시 설정의 `pluginConfigs`로 바꾸는 방법도 연결은 되지만(`mcp__plugin_gscode_gscode__*`), 평소 로그인을 쓰는 방식에서는 사용자 설정을 읽지 않으므로 쓸 수 없고 사용자 MCP 서버도 함께 붙습니다. 두 방식 모두 도구 이름의 끝부분은 스킬 문서와 같습니다.
3. **기록 읽기**: stream-json의 시작 이벤트에 도구·스킬·플러그인·MCP 연결 상태가 나옵니다. `Skill` 호출과 MCP 도구 호출의 입력은 `assistant` 이벤트의 `tool_use`, 결과는 `user` 이벤트의 `tool_result`에서 읽습니다. 이 버전은 MCP 도구를 처음부터 주지 않고, 모델이 `ToolSearch`로 불러온 뒤 씁니다.

파일럿에서 알게 된 것:

- **읽기 전용 명령은 막지 못합니다.** Claude Code가 읽기 전용으로 판정한 명령(`ls`, `cat`, `git remote -v` 등)은 권한을 묻지 않고 바로 실행되므로, 실행기의 셸 거부는 권한 요청이 오는 명령에만 적용됩니다. 같은 명령도 실행마다 판정이 달랐습니다. 보고서에는 `(자동 실행)`으로 표시합니다.
- **대화 중 HTTP 401**: Claude Code가 OAuth로 다시 연결하려 하고, mock에는 OAuth 주소가 없어 `Dynamic Client Registration rejected (HTTP 404)` 도구 오류가 됩니다. 실제 서버라면 브라우저 동의로 넘어갑니다.
- **비용**: 보고서의 금액은 Claude Code가 결과마다 붙이는 `total_cost_usd`(같은 사용량을 API 요금으로 친 값)입니다. 이 값은 세션 누적이라 여러 턴이면 마지막 값을 씁니다. 구독 로그인(`apiKeySource: none`)이면 청구되지 않고 플랜 사용량에서 빠지며, API 키로 돌리면 그 금액이 청구됩니다. 보고서의 「로그인」 줄에 어느 쪽인지 적힙니다. 트리거는 `Skill`을 부르는 순간 실행을 끊으므로 그 실행은 합계에 빠집니다.
- **영어 문장**: 모델이 도구 사이에 "Bash didn't work, so I'll check with PowerShell." 같은 영어 문장을 사용자에게 보이게 쓰는 경우가 있어, 채점 경고로 남깁니다.
