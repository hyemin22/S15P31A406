# ADR 0050: Windows AI 준비는 데스크톱 앱을 기준으로 확인

- 상태: 채택
- 날짜: 2026-11-04
- 관련: S15P31A406-509, ADR 0027, ADR 0042

## 배경

사내 QA PC에는 ChatGPT 앱이 있지만 독립 `codex` 명령은 없을 수 있다. 기존 설치기는 앱과 CLI를 모두 요구해 불필요한 Codex 설치 스크립트를 다운로드했고, 다운로드·서명·파일 처리 실패를 같은 PC 정책 안내로 표시했다. 앱과 CLI가 모두 있는 개발 PC의 검증으로는 이 경로를 확인할 수 없었다.

## 결정

- ChatGPT의 Codex 기능은 Windows 앱 패키지 `OpenAI.Codex`, Claude는 앱 패키지 또는 공식 데스크톱 실행 파일로 설치 여부를 확인한다. PATH의 `codex`·`claude` 명령과 URL 등록만으로 앱 설치를 판단하지 않는다.
- 독립 AI CLI의 탐지·설치·버전 검사를 설치 및 앱 실행 경로에서 제거한다. ChatGPT 미설치는 Microsoft Store 제품 `9PLM9XGG6VKS`를 WinGet의 `msstore` 소스로 설치하고 앱을 재탐지한다(1.1.5). 일반 패키지의 user/machine 설치 범위를 강제하지 않고 약관 입력이 가능한 창에서 설치 종료를 기다린다. 취소·실패·재부팅 필요 시 연결 설정 전에 중단한다. Claude 미설치는 공식 데스크톱 설치 경로를 사용한다.
- GSCode 전용 marketplace·플러그인·MCP 설정을 앱이 읽는 사용자 설정에 준비한다. ChatGPT는 `config.toml`, Claude Code 탭은 `.claude.json`과 `.claude/settings.json`을 사용한다. 사용자 인증 파일을 읽거나 수정하지 않는다. 플러그인 로딩·로그인·MCP 연결 동의는 앱이 진행한다.
- 사용자가 실행한 설치기의 서버 주소로 GSCode 전용 연결을 자동 전환한다. 별도 서버 전환 확인창은 두지 않으며 연결 차이 검사·백업·변경 계획 재검증을 유지한다. 변경 대상은 기존 486의 GSCode 소유 키로 한정하고 백업·체크포인트·원자적 파일 교체·롤백을 유지한다. 다른 마켓 위치, 읽을 수 없는 설정, 동시 변경이 발견되면 덮어쓰지 않는다.
- 앱에 MCP 도구가 노출되지 않는 Codex 보완 호출만 ChatGPT 앱 패키지에 포함된 엔진을 사용한다. 독립 CLI나 PATH를 검색하지 않으며, 이 보완 경로의 준비 여부는 설치 확인·설치 완료·앱 열기의 조건이 아니다. Claude에 Codex 보완 경로를 적용하지 않는다.
- 설치 확인 보고서 2는 데스크톱 앱·Git·WSL2·Docker 상태를 전달한다. 포털은 이전 보고서 1도 읽되 독립 CLI 상태를 앱 설치 판정에 사용하지 않는다. 앱 설치, 설정 준비, 앱 열기 요청, 실제 서버 인증 완료를 구분한다.

사용자 TOML의 들여쓰기·인용 키·줄 끝 주석을 인식하고 여러 줄 문자열 안의 테이블 예시는 변경하지 않는다. 자동 변경할 수 없는 인라인·점 표기 GSCode 설정은 쓰기 전에 거절해 기존 설정을 보존한다.

상태 JSON은 같은 볼륨에서 원자적으로 교체한다. 읽기 잠금으로 인한 일시 실패만 최대 1초 재시도하고 지속 잠금·권한 오류는 기존 파일을 유지한 채 실패한다.

## 검증과 제한

1.1.7(2026-11-05)은 사용자의 명시적 요청에 따라 ChatGPT 설치를 숨은 프로세스로 실행하고 `--silent --accept-source-agreements --accept-package-agreements`를 추가한다. 위 결정의 약관 입력 창은 이 버전부터 ChatGPT에 표시하지 않는다. Store 로그인·Windows 권한은 필요할 수 있으며 Docker 등 다른 패키지의 이용 조건을 자동 승인하는 변경은 아니다. 설치 종료·앱 재탐지·실패·재부팅 분기는 유지한다.

앱 있음/없음과 CLI 없음, Store 설치 인수·완료·미완료·취소·실행 실패·재부팅, 실제 NSIS 제어 흐름, 두 AI 설정 준비·서버 전환·롤백·다른 설정 보존을 격리된 fixture로 검사한다. winget 실행 파일은 기록기로 대체하며 실제 사용자 앱을 제거하거나 설치하지 않는다. Store의 실제 설치·계정 로그인·조직 정책은 사내 QA PC에서 별도 확인해야 한다.

470의 WSL·Docker 준비 변경을 병합한 상태에서 검사한다. 앱만 탐지하도록 바꾸더라도 필수 WSL2·Docker 준비와 재부팅·권한 취소·로컬 WSL2 엔진 검사를 유지한다. 보고서 2는 AI 앱·Git·WSL2·Docker 5개 항목을 제공하고 WSL 항목이 없는 이전 보고서는 WSL만 미확인으로 표시한다.

## 근거

- [OpenAI 공식 Windows 배포: 앱과 독립 CLI의 구분 및 Store 제품](https://learn.chatgpt.com/docs/enterprise/windows-deployment)
- [OpenAI 로컬 마켓과 앱 플러그인 설정](https://developers.openai.com/plugins/build/plugins)
- [Claude Desktop 시작: 터미널 CLI는 별도 선택](https://code.claude.com/docs/en/desktop-quickstart)
- [Claude Code 탭의 공유 설정·MCP·플러그인](https://code.claude.com/docs/en/desktop)
