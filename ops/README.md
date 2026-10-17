# 운영 관리 (ops)

GSCode 운영 관리 기능(서비스 모니터링, 활용도 분석, 비활성 서비스 Lifecycle 관리)의 프론트엔드와 백엔드입니다.

| 디렉터리 | 스택 | 로컬 포트 |
| --- | --- | --- |
| [`frontend/`](frontend/README.md) | Vue 3, TypeScript, Vite, Vue Router, Pinia, shadcn-vue | 5173 |
| [`backend/`](backend/README.md) | Kotlin, Spring Boot 4, Gradle, PostgreSQL 16 | 8080 |

FE 개발 서버는 `/api` 요청을 BE로 프록시합니다.
