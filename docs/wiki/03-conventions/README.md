# 컨벤션

| 문서 | 내용 |
| --- | --- |
| [Git 컨벤션](git-convention.md) | 브랜치 전략, 커밋 메시지, MR 규칙 |
| [코드 컨벤션](code-convention.md) | Kotlin, TypeScript/Vue, REST API, DB 규칙 |
| [개발 환경](dev-environment.md) | 팀 공통 버전(Node, npm 등), 의존성 설치 방법, 로컬 세팅 |
| [로컬 통합 테스트](local-e2e.md) | 인증·배포·운영을 함께 띄워 실제 로그인부터 배포 승인까지 확인하는 방법 |
| [로컬 Kubernetes와 Harbor 연결](local-k8s-harbor.md) | Docker Desktop Kubernetes가 Harbor 이미지를 받게 한 방법, 실험 기록, 확인 스크립트 |

컨벤션은 사람과 AI 코딩 에이전트에 똑같이 적용됩니다. 요약본은 루트의 [`AGENTS.md`](../../../AGENTS.md)에 있습니다.
가능한 규칙은 문서보다 도구(ktlint, ESLint, Prettier, `.editorconfig`)로 강제합니다.
