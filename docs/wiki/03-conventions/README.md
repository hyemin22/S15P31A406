# 컨벤션

| 문서 | 내용 |
| --- | --- |
| [Git 컨벤션](git-convention.md) | 브랜치 전략, 커밋 메시지, MR 규칙 |
| [코드 컨벤션](code-convention.md) | Kotlin, TypeScript/Vue, REST API, DB 규칙 |
| [개발 환경](dev-environment.md) | 팀 공통 버전(Node, npm 등), 의존성 설치 방법, 로컬 세팅 |
| [Windows 설치기 다운로드](launcher-download.md) | 단기 다운로드 권한·검증 캐시·격리 Chrome 측정 방법 |
| [로컬 통합 테스트](local-e2e.md) | 인증·배포·운영을 함께 띄워 실제 로그인부터 배포 승인까지 확인하는 방법 |
| [로컬 Kubernetes와 Harbor 연결](local-k8s-harbor.md) | Docker Desktop Kubernetes가 Harbor 이미지를 받게 한 방법, 실험 기록, 확인 스크립트 |
| [AWS 인프라 구축 매뉴얼](aws-infra-setup.md) | Terraform으로 AWS 계정 자원을 만들고 EKS 배포 경로·Jenkins·배포 플랫폼 연결까지 하는 순서, 단계별 키와 값 |
| [팀원 AWS CLI 세팅 매뉴얼](aws-cli-setup.md) | 팀원 PC에 프로젝트 AWS 계정용 `gscode` 프로필을 세팅하는 순서, 전용 IAM 사용자 발급, EKS 연결, 키 교체 |
| [챌린지 측정 구성 켜고 끄기](challenge-capacity-runbook.md) | 챌린지 5,000명 측정 때만 platform 노드 최대 5·RDS medium·Redis AOF 등을 켜고 되돌리는 순서, 멈춤 공지, 시간당 비용, 점검 명령 |
| [운영 AWS 종료 기록 (2026-11-20)](aws-teardown-2026-11.md) | 프로젝트 마무리로 운영 AWS 자원을 모두 지운 순서, 남은 것, AWS 밖에 남는 영향(CI master 잡 실패 등) |
| [AWS 인프라 첫 설치 트러블슈팅 기록](aws-infra-troubleshooting.md) | 첫 운영 설치에서 막힌 곳(EKS 매니페스트, 노드 pod 한도, Docker와 ufw, Ansible 등)의 원인과 조치 |
| [플랫폼 보안 취약점 점검·패치 기록 (2026-11)](security-review-2026-11.md) | KISA 7분류·OWASP API Top 10 기준 점검 과정, 발견 취약점과 원인, 수정 MR과 운영 적용 순서, 남은 위험, 트러블슈팅 |

컨벤션은 사람과 AI 코딩 에이전트에 똑같이 적용됩니다. 요약본은 루트의 [`AGENTS.md`](../../../AGENTS.md)에 있습니다.
가능한 규칙은 문서보다 도구(ktlint, ESLint, Prettier, `.editorconfig`)로 강제합니다.
