# PGlite ↔ Spring/JDBC 검증

관련: S15P31A406-460(1단계), S15P31A406-468(후속 DB 관리), [ADR 0045](../../docs/wiki/02-architecture/adr/0045-tray-host-and-pglite-local-runtime.md).
요구사항의 개발 가드레일·표준 템플릿·개발 테스트 환경에 해당한다.

Windows에서 PGlite의 파일 저장·PostgreSQL 소켓과 현재 앱 템플릿의 JDBC 구성을 시험하는 **격리 검증 도구**다. C# Tray 제안은 철회했으며([ADR 0046](../../docs/wiki/02-architecture/adr/0046-wsl-docker-local-runtime.md)), 이 호환성 검증만 선택 도구로 보존한다. 설치기나 일반 앱 실행에 연결하지 않는다. 플랫폼·운영 PostgreSQL 16과 공용 DB 스키마도 변경하지 않는다.

## 실행

JDK 21, Node.js 24, npm이 PATH에 있어야 한다. 저장소 루트 PowerShell에서 실행한다.

```powershell
npm.cmd --prefix tools/pglite-probe ci --ignore-scripts --no-audit --no-fund
.\gradlew.bat -PpgliteProbe :pglite-probe:test :pglite-probe:ktlintCheck
```

최초 실행에는 npm·Maven·Gradle 배포본을 받을 네트워크 권한이 필요하다. `-PpgliteProbe`가 없으면 이 모듈은 일반 Gradle 빌드에 포함되지 않는다. `node_modules`가 없으면 테스트가 실패하며 설치를 자동으로 생략하거나 성공으로 처리하지 않는다.

- 결과: `build/reports/tests/test/index.html`, `build/test-results/test/`.
- 데이터: 실행별 `build/probe-data/<UUID>/`에 테스트가 만든 합성 데이터만 둔다. 테스트 종료 시 보존하며 Gradle `clean` 대상인 일회성 검증 자료다. 사용자 프로젝트·실제 DB 경로는 받지 않는다.
- 각 테스트가 Node 자식을 띄우고 OS가 할당한 `127.0.0.1` 포트를 사용한다. JDBC 연결을 닫은 뒤 stdin으로 종료를 요청하고 `CLOSED`·종료 코드를 검사한다.
- 시작 40초, 정상 종료 15초, Node 생존 60초 상한을 둔다. 초과 시 해당 테스트가 직접 만든 Node만 종료하고 테스트를 실패시킨다. Tray의 실제 Job Object·재기동 복구는 후속 구현 대상이다.

## 검증 구성

2026-11-03 Windows x64에서 실행한 구성:

| 요소 | 버전 / 설정 |
| --- | --- |
| Node / npm / Java | 24.18.0 / 11.16.0 / 21.0.11 |
| PGlite / Socket | 0.5.14 / 0.2.17 (`package-lock.json` 고정) |
| DB 메타데이터 | PostgreSQL **18.6** — 운영의 16과 다름 |
| Spring Boot / Kotlin | 4.1.1 / 2.3.21 |
| AWS JDBC Wrapper / pgjdbc | 4.5.0 / 42.7.13 |
| HikariCP / Flyway / Hibernate | 7.0.2 / 12.4.0 / 7.4.5.Final |
| 일반 앱 풀 / 소켓 연결 수 | 1 / 1 |

일반 앱 검증은 템플릿과 같은 드라이버·풀·JPA 설정을 갖는 최소 Boot 컨텍스트다. 앱 전체 E2E가 아니다. 마이그레이션은 템플릿의 실제 `MigrateOnly.kt`와 `db/test-migration/ok`, `broken` SQL을 테스트 소스로 직접 참조한다. 사본을 만들어 별도로 유지하지 않는다. 이 도구의 라이브러리 버전은 템플릿 변경 시 함께 검토한다.

## 확인한 동작과 제약

2026-11-03 최종 실행: **JUnit 테스트 5개 통과(실패·건너뜀 0), ktlintCheck 통과**, `node --check server.mjs` 통과. 실패용 SQL의 예외 로그는 롤백·복구 테스트의 의도된 입력이며 최종 테스트 실패가 아니다.

| 검증 | 확인 내용 |
| --- | --- |
| JDBC | 연결·메타데이터·prepared statement·한글·JSONB·BIGSERIAL, commit/rollback, SQL 오류 후 rollback과 재사용 |
| 영속·분리 | 정상 close 후 같은 파일 DB를 다시 열어 데이터 보존, 다른 프로젝트 디렉터리에 테이블 없음 |
| 앱 실행 | AWS Wrapper + Hikari(1) + Hibernate 초기화·트랜잭션 rollback, Flyway 기본 비활성, 풀 고갈 시 대기 제한과 반환 후 복구 |
| 다중 연결 제약 | JDBC 연결 A의 `SET application_name`이 연결 B에서도 보임. 서로 독립된 PostgreSQL 세션으로 취급할 수 없음 |
| 마이그레이션 | 세션 잠금 설정으로 실제 템플릿의 V1·V2 실행과 재실행 시 중복 적용 방지 통과. 그룹 실패 시 DDL·이력 롤백 후 수정된 SQL로 재시도 통과 |

설정 없는 최초 검증에서는 다음 실패를 확인했다.

1. 풀 1에서 Flyway를 켜면 두 번째 연결을 얻지 못해 Hikari 대기 제한으로 실패한다.
2. 템플릿의 마이그레이션 전용 풀 2와 소켓 2에서 기본 transactional advisory lock을 사용하면 마이그레이션이 대기했다. JDBC 타임아웃·JUnit 인터럽트만으로 즉시 정리되지 않아 검증용 Node를 종료했다. 이 결과를 일반 PostgreSQL 동시성으로 해석하지 않는다.
3. 소켓 패키지 구현은 PostgreSQL `CancelRequest`를 무시하며 TLS 요청에는 미지원으로 응답한다. SQL 실행 시간 제한·취소가 일반 PostgreSQL처럼 작동한다고 가정하지 않는다. 장시간 쿼리와 비정상 종료 후 데이터 복구는 4단계에서 검증한다.
4. 실패한 마이그레이션의 DDL은 롤백됐지만, 같은 PGlite에 재연결해 재시도하면 서버 prepared statement 이름이 충돌했다(`S_6 already exists`). 로컬 JDBC의 `prepareThreshold=0`과 새 풀 연결의 `DISCARD ALL`을 함께 적용해 세션 재사용을 관리한다.

## 후속 런타임에 넘길 설정

```properties
# PGlite 전용 로컬 프로파일. 운영 프로파일에 적용하지 않는다.
spring.datasource.driver-class-name=software.amazon.jdbc.Driver
# port는 본체가 할당한 실제 loopback 포트로 대체한다.
spring.datasource.url=jdbc:aws-wrapper:postgresql://127.0.0.1:<port>/postgres?wrapperPlugins=&sslmode=disable&prepareThreshold=0&connectTimeout=5&socketTimeout=10
spring.datasource.hikari.maximum-pool-size=1
spring.datasource.hikari.minimum-idle=1
spring.datasource.hikari.connection-init-sql=DISCARD ALL
spring.jpa.hibernate.ddl-auto=none
spring.flyway.enabled=false

# 마이그레이션 전용 실행에 추가한다.
spring.flyway.postgresql.transactional-lock=false
spring.flyway.group=true
spring.flyway.clean-disabled=true
spring.flyway.lock-retry-count=0
```

`transactional-lock=false`는 잠금 전체나 SQL 트랜잭션을 끄는 설정이 아니다. [Flyway 공식 문서](https://documentation.red-gate.com/flyway/reference/configuration/flyway-namespace/flyway-postgresql-namespace/flyway-postgresql-transactional-lock-setting)의 세션 advisory lock 전환이다. 설치된 Flyway 12.4.0의 PostgreSQL 구현은 이 설정에서 단일 JDBC 연결을 사용한다. 템플릿의 `MigrateOnly`는 풀 최대치를 2로 지정하지만 위 설정으로 실제로는 한 연결만 빌리므로 소켓 상한 1에서도 동작한다. 후속 런타임에서는 마이그레이션 풀도 1로 명확히 분리하는 방안을 검토한다.

본체는 **앱 중지 → DB 단독 소유 확인 → 마이그레이션 → 연결 종료 확인 → 앱 실행**을 직렬화해야 한다. 에이전트 SQL 조회·테스트를 실행 중 앱 DB에 별도 연결로 끼워 넣지 않는다. 테스트는 별도 데이터 디렉터리를 사용한다. 일반 앱의 풀 1도 `REQUIRES_NEW`처럼 두 연결이 필요한 코드를 지원하는 것은 아니다.

`DISCARD ALL`은 새 물리 연결의 세션 상태를 초기화하므로 다른 클라이언트가 같은 DB를 사용 중일 때 실행하면 안 된다. 소켓 상한 1과 소유권 직렬화가 전제다. [pgjdbc의 `prepareThreshold=0`](https://jdbc.postgresql.org/documentation/server-prepare/)은 서버 측 이름 있는 prepared statement 사용을 끄며 JDBC의 파라미터 바인딩은 유지한다.

## 채택 범위

기본 로컬 개발 경로의 구현을 진행할 근거는 확보했지만 PGlite를 운영 PostgreSQL의 완전한 대체로 판정하지 않는다.

- 소켓 1·앱 풀 1, 로컬 Flyway 세션 잠금, `prepareThreshold=0`·새 연결 세션 초기화, 앱/마이그레이션 직렬 실행을 채택 조건으로 둔다.
- PGlite는 PostgreSQL 18.6이므로 PostgreSQL 16 대상의 기존 CI/Testcontainers 검증을 유지한다. PostgreSQL 18 전용 SQL·확장을 템플릿 표준으로 채택하지 않는다.
- 역할·비밀번호 인증·RDS IAM·TLS, 독립 세션·동시성·운영 확장 호환성은 이 테스트의 보장 범위가 아니다. 예제 JDBC 계정 문자열을 접근 제어로 취급하지 않는다.
- 영속성 검증은 **정상 종료 후 재시작**이다. 강제 종료·전원 중단·패키지 업그레이드·백업/복구는 미검증이며 자동 데이터 변환이나 초기화는 하지 않는다.
- Tray 중복 기동·IPC 인증·브라우저 cold start·프로세스 소유권·설치기 전환은 ADR의 후속 단계 통과 조건으로 남긴다.

참고: [PGlite](https://pglite.dev/docs/), [PGlite Socket의 다중 연결 설명](https://pglite.dev/docs/pglite-socket).
