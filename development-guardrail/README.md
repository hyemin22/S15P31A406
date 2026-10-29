# 개발 가드레일

현업이 AI로 만든 앱이 회사 기준을 지키게 하는 장치들의 원본입니다. 설계는 [개발 가드레일 설계](../docs/wiki/02-architecture/guardrail-design.md)에 있습니다.

| 폴더 | 역할 | 도착하는 곳 | 상태 |
| --- | --- | --- | --- |
| [`plugins/`](plugins/README.md) | GSCode 플러그인 (기획·배포 스킬, MCP 연결) | 사용자 PC | 첫 버전 |
| [`templates/`](templates/README.md) | 사용자 프로젝트 템플릿 (정적 앱 `frontend`, FE+BE+DB `fullstack`, AI 안내 `AGENTS.md`·`CLAUDE.md` 포함) | 사용자 프로젝트 | 첫 버전 |
| [`agents/`](agents/README.md) | AI 안내 파일(각 템플릿에 둠)과 Git Hook의 설계 | 사용자 프로젝트 | 설계만 (Hook은 #37) |
| [`checks/`](checks/README.md) | 구조·Lint·빌드·비밀정보 검사 코드 | 사용자 프로젝트(사본), Jenkins(원본) | 뼈대 |
| [`policies/`](policies/README.md) | 규칙 G-01~의 원본 | Jenkins | 뼈대 |
| [`samples/`](samples/README.md) | 가드레일 검증용 샘플 앱 | 없음 | 뼈대 |
| [`tests/`](tests/README.md) | 가드레일 자체 테스트 | 없음 | 뼈대 |

"뼈대"인 폴더에는 아직 이 README만 있습니다. 내용은 각 담당 작업에서 채웁니다.
