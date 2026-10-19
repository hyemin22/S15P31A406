# 배포 플랫폼 Backend

GSCode 배포 플랫폼 API(프로젝트 등록, 배포 요청·승인, 이력)의 백엔드입니다.

- 스택: Kotlin 2.3, Spring Boot 4.1, Gradle Kotlin DSL, JDK 21
- 구성: Spring Web MVC, Data JPA, Validation, Actuator + Prometheus, springdoc-openapi
- 품질: ktlint (`./gradlew ktlintCheck`, `build`에 포함)
- 테스트: JUnit 5, Testcontainers(PostgreSQL 16). Docker가 필요합니다.

## 실행

```sh
./gradlew bootRun   # compose.yaml의 PostgreSQL 16을 띄운 뒤 local 프로필로 앱 실행
```

- DB 컨테이너를 처음 만들 때 `src/main/resources/db/schema.sql`(스키마)과 `db/local-seed.sql`(개발용 회원·템플릿·데이터 소스)을 실행합니다.
- 스키마를 바꾼 뒤에는 `docker compose down -v`로 DB를 지우고 다시 실행합니다. 이미 만든 DB에는 스키마 변경이 자동으로 반영되지 않습니다.
- Hibernate는 테이블을 만들지 않고 엔티티와 테이블이 맞는지만 검사합니다(`ddl-auto: validate`).

| 주소 | 내용 |
| --- | --- |
| `/actuator/health` | 헬스체크 |
| `/actuator/prometheus` | Prometheus 메트릭 |
| `/swagger-ui.html` | Swagger UI |

## 임시 인증 (local·test 프로필)

인증 서버가 플랫폼 JWT를 발급하기 전까지, local·test 프로필에서는 `X-Member-Id` 헤더의 값을 로그인한 회원 ID로 씁니다.

```sh
curl -H "X-Member-Id: 1" http://localhost:8080/api/v1/...
```

- 시드의 회원 ID 1은 현업자(`DEVELOPER`), 2는 승인자(`REVIEWER`)입니다.
- 다른 프로필에서는 이 헤더를 무시하고 모든 요청을 비로그인(ERR-COMMON-02)으로 처리합니다. 운영 환경에서 local·test 프로필을 켜지 않습니다.

## 빌드·검사

```sh
./gradlew build          # 컴파일 + ktlintCheck + 테스트
./gradlew ktlintFormat   # Kotlin 포맷 자동 수정
```
