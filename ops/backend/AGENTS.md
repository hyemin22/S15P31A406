# AGENTS.md (운영 관리 Backend)

> 운영 관리 백엔드에서 작업할 때의 진입점입니다. 상위 규칙은 [운영 관리 AGENTS.md](../AGENTS.md)와 [루트 AGENTS.md](../../AGENTS.md)를 따릅니다.
> 실행 방법은 [README](README.md)를 봅니다.

## 작업 전에 읽을 문서

| 작업 | 먼저 읽을 문서 |
| --- | --- |
| 패키지·계층 추가, 도메인 간 호출 | [아키텍처 개요](docs/architecture/overview.md) |
| 코드 작성 (DTO, 엔티티, 예외, 로깅, 테스트) | [코드 컨벤션](docs/conventions/code.md) |
| API 추가·변경 | [API 규칙](docs/conventions/api.md), [API 명세](../../docs/wiki/02-architecture/api-spec.md) |
| 엔티티·테이블 변경 | [코드 컨벤션 §10](docs/conventions/code.md#10-db-스키마), [ERD](docs/erd.md) |
| 설정값·환경 변수 추가 | [환경 변수 규칙](docs/conventions/environment.md) |
| 문서 추가·수정 | [문서 작성 규칙](docs/conventions/documentation.md) |

## 놓치기 쉬운 규칙

- 기본 패키지는 팀 컨벤션(`com.gscode`)과 달리 `kr.co.gscode.management`입니다.
- Flyway를 쓰지 않습니다. 스키마를 바꾸면 같은 MR에서 `src/main/resources/schema.sql`, `docs/erd.md`의 그림과 DDL을 함께 고칩니다([ADR-0001](docs/adr/0001-schema-sql-instead-of-flyway.md)).
- 새 오류 코드는 코드보다 [API 명세의 오류 코드](../../docs/wiki/02-architecture/api-spec.md#오류-코드)에 먼저 추가합니다.

## 완료 전 검사

이 디렉터리(`ops/backend`)에서 실행합니다.

```sh
./gradlew ktlintFormat   # 포맷 자동 수정
./gradlew build          # 컴파일 + ktlintCheck + 테스트
```

- Docker가 없으면 Testcontainers 통합 테스트는 건너뜁니다. 건너뛰었다면 MR에 적습니다.
