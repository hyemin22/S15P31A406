# GSCode 플러그인 마켓플레이스

이 폴더가 GSCode 플러그인의 배포 단위입니다. 폴더 전체가 Claude Code와 Codex의 마켓플레이스 루트이고, 포털 다운로드(GUIDE-05)로 이 폴더를 묶어 내려보냅니다. 설계는 [개발 가드레일 설계](../../docs/wiki/02-architecture/guardrail-design.md#gscode-플러그인)에 있습니다.

```text
plugins/                         # 마켓플레이스 루트
├── .claude-plugin/
│   └── marketplace.json         # Claude Code 목록
├── .agents/plugins/
│   └── marketplace.json         # Codex 목록
└── gscode/                      # 플러그인 본체
    ├── .claude-plugin/
    │   └── plugin.json          # Claude Code 매니페스트 (MCP 서버 주소 입력)
    ├── plugin.json              # Codex 매니페스트 (Agent Plugins 형식)
    ├── .mcp.json                # Claude Code용 MCP 연결
    ├── mcp.json                 # Codex용 MCP 연결
    ├── README.md                # 사용자 설치 안내
    └── skills/
        ├── gscode-plan/         # 기획 스킬과 기획서·매니페스트 양식
        └── gscode-deploy/       # 확인용 배포·실패 대응·공개 요청 스킬
```

## Windows 시작 도우미

포털의 GUIDE-05는 이 플러그인과 tools/start-launcher를 한 ZIP으로 제공합니다. [설치·개발 이어가기](../../docs/wiki/03-conventions/start-launcher.md)를 참고하세요. 도우미용 마켓은 기존 수동 설치와 충돌하지 않도록 gscode-start로 묶으며, 원본 마켓 이름은 그대로 유지합니다.

## 로컬에서 시험하기

저장소를 내려받은 팀원은 이 폴더를 그대로 마켓플레이스로 추가합니다. 로컬 폴더로 추가한 마켓플레이스는 파일을 그 자리에서 읽으므로, 스킬을 고친 뒤 새 세션을 열거나 `/reload-plugins`를 실행하면 바로 반영됩니다.

```bash
claude plugin marketplace add ./development-guardrail/plugins
```

```bash
claude plugin install gscode@gscode
```

## 검증

커밋하기 전에 매니페스트와 마켓플레이스 파일을 검사합니다.

```bash
claude plugin validate ./development-guardrail/plugins
```

```bash
claude plugin validate ./development-guardrail/plugins/gscode
```

Codex 파일(`plugin.json`, `mcp.json`, `.agents/plugins/marketplace.json`)은 아직 자동 검증 도구가 없으므로, Codex에서 직접 설치해 확인합니다.

## 새 버전 배포

1. `gscode/.claude-plugin/plugin.json`과 `gscode/plugin.json`의 `version`을 함께 올립니다. 버전을 올리지 않으면 이미 설치한 사용자는 새 내용을 받지 못합니다.
2. 두 스킬과 두 MCP 설정이 서로 같은 내용을 가리키는지 확인합니다.
3. 검증을 통과한 뒤 포털 다운로드 묶음을 갱신합니다.
