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

## GitLab 연동

저장소 Fork(REPO-01)·연결(REPO-02)·브랜치 조회(REPO-04)는 GitLab API를 부릅니다. 설정은 환경 변수로 넣습니다.

| 환경 변수 | 내용 |
| --- | --- |
| `GITLAB_BASE_URL` | GitLab 주소 (예: `https://lab.ssafy.com`) |
| `GITLAB_TOKEN` | 템플릿 저장소 읽기와 Fork 권한이 있는 토큰(봇 계정 PAT 또는 그룹 토큰) |
| `GITLAB_FORK_NAMESPACE` | Fork한 앱 저장소를 만들 그룹 경로. 비우면 토큰 계정의 개인 네임스페이스 |

- 로컬에서는 `deployment/backend/.env`(커밋 금지)에 넣으면 앱이 읽습니다. **값이 있는 키만** 적습니다. `DB_URL=`처럼 빈 값을 적으면 기본값 대신 빈 값이 쓰입니다.
- 설정이 없으면 GitLab을 부르는 API는 ERR-COMMON-07(502)로 응답합니다. 나머지 API는 그대로 쓸 수 있습니다.
- 저장소 주소(`app.repo_url`)는 Base URL을 뺀 경로(`group/project`)로 저장합니다. 템플릿 주소(`template.repo_url`)는 전체 URL과 경로를 모두 씁니다.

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
