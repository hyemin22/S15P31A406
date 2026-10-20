# 운영 관리 (ops)

GSCode 운영 관리 기능(서비스 모니터링, 활용도 분석, 비활성 서비스 Lifecycle 관리)의 프론트엔드와 백엔드입니다.

| 디렉터리 | 스택 | 로컬 포트 |
| --- | --- | --- |
| [`frontend/`](frontend/README.md) | Vue 3, TypeScript, Vite, Vue Router, Pinia, shadcn-vue | 5173 |
| [`backend/`](backend/README.md) | Kotlin, Spring Boot 4, Gradle, PostgreSQL 16 | 8080 |

FE 개발 서버는 `/api` 요청을 BE로 프록시합니다.

## 문서

| 문서 | 내용 |
| --- | --- |
| [AGENTS.md](AGENTS.md) | 작업 진입점(사람·AI 에이전트 공통): 읽을 문서, 규칙, 완료 전 검사 |
| [기능 명세서 v0.7](운영관리_기능명세서_v0.7.md) | 상태 모델, 앱 타입별 운영 방식, 관측·활용도·정리 동작 규칙 |
| [API 명세서 v0.7](운영관리_API명세서_v0.7.md) | API 16개의 경로·권한·요청·응답, 배포 플랫폼에 필요한 API |

기능 명세서와 API 명세서는 함께 봅니다. 동작이나 API를 바꾸면 같은 MR에서 두 문서를 함께 고칩니다.
