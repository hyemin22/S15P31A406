# 0035. 앱 전용 DB는 공용 RDS에 앱·버전마다 따로 두고, pod는 RDS IAM 인증으로 접속하며, 공개 승인 때 공개 DB를 복제해 마이그레이션한다

- 상태: 제안
- 날짜: 2026-10-28
- 결정자: 정예준
- 관련: S15P31A406-288, 공통 모듈 샘플(#36), 공개 배포(#55), 배포 승인(#47), 롤백(#56), 폐기 전 데이터 백업(#126), 운영 데이터 연결 검토(#116), 환경 변수(#115), [ADR 0011](0011-promote-dev-pod-on-approval.md)(일부 수정), [ADR 0014](0014-gitops-deploy-repo-argocd.md), [ADR 0019](0019-mcp-tools-from-rest-api.md), [ADR 0023](0023-platform-ci-gitlab-runner-gitops.md), [ADR 0026](0026-shared-db-schema-source-and-versioned-changes.md), [ADR 0033](0033-two-stage-inactive-cleanup.md), [ADR 0034](0034-app-env-parameter-store-external-secrets.md)

## 배경

- 현업자 앱(`fullstack` 템플릿)이 입력·저장 기능을 가지려면 DB가 필요합니다. 데이터 소스 권한 `PRIVATE_APP_TABLE`(공용 PostgreSQL, 테이블명 없음)은 등록·공개 요청 선택·심사까지만 됩니다(2026-10-27 확인).
- 앱별 DB 계정·공간 발급, 앱 pod에 접속 정보 넣기, 템플릿 백엔드의 DB 연결(#36), 운영 관리의 폐기 백업·삭제(#126, 운영은 가짜 구현 `OPS_SHARED_TABLES_MODE=fake`)가 없습니다.
- 앱 타입 `FE_BE_DB`는 「pod 안에서 DB(SQLite, MySQL 등)를 실행」으로 정의돼 있지만, 앱 차트에 데이터 볼륨이 없어 중지(pod 0개) 때 데이터가 사라집니다([ADR 0033](0033-two-stage-inactive-cleanup.md) 영향, 운영 관리 기능 명세 미결 13). 프로젝트 등록 MCP는 `fullstack`이면 `FE_BE`로 만듭니다.
- 공개 승인은 심사한 확인용 pod를 다시 빌드하지 않고 그대로 공개합니다([ADR 0011](0011-promote-dev-pod-on-approval.md)). DB가 생기면 「확인용 pod가 어떤 데이터로 테스트하고, 승인 때 공개 데이터의 스키마를 언제 바꾸는가」를 정해야 합니다.

사용자가 정한 원칙(Jira S15P31A406-288 설명)입니다.

- 공개 요청 때 앱 전용 DB를 요청할 수 있고, 승인되면 플랫폼 RDS에 앱 전용 공간을 만듭니다.
- RDS 계정(비밀번호)을 현업자와 앱에 노출하지 않습니다.
- pod 안의 앱은 워크로드 신원으로 식별합니다. pod 밖에서는 현업자·관리자만 플랫폼(인증 서버 로그인)을 거쳐 SQL을 실행합니다.
- 앱은 JDBC·JPA를 그대로 씁니다.
- 프로젝트를 폐기하면 백업한 뒤 지웁니다.

## 검토한 선택지

### pod의 접속 방식

1. **자체 JDBC 드라이버 + HTTP API**: JPA와 호환이 어려워 제외했습니다.
2. **플랫폼 DB 프록시**: 앱은 표준 JDBC로 플랫폼이 만든 프록시에 접속하고, 프록시가 ServiceAccount 토큰을 확인한 뒤 앱 역할로 RDS에 대신 접속합니다. 모든 SQL이 플랫폼을 지나가 감사·통제가 쉽습니다. 대신 PostgreSQL 프로토콜 프록시(인증 핸드셰이크, TLS, 확장 쿼리, COPY, 취소 요청)를 직접 만들고, 모든 앱 트래픽의 장애 지점과 성능 책임을 집니다.
3. **RDS IAM 인증 + EKS Pod Identity**: 앱 pod가 AWS JDBC Wrapper로 15분짜리 IAM 토큰을 만들어 접속합니다. 비밀값이 없고 AWS 권장 방식입니다. 대신 SQL이 플랫폼을 지나가지 않아 DB 감사는 pgaudit 로그로 하고, 배포 플랫폼에 범위를 좁힌 IAM·EKS 권한이 필요하며, 로컬 E2E는 다른 경로(비밀번호)가 필요합니다.

### 버전과 데이터

- **A. 같은 DB를 확인용·공개가 공유**: 단순합니다. 대신 심사 전 코드(확인용 pod, 그 마이그레이션)가 공개 데이터를 바로 바꾸고, 테스트 데이터가 공개 데이터에 섞입니다. 마이그레이션이 실패하거나 승인되지 않아도 공개 DB의 스키마가 이미 바뀌어 있습니다.
- **B. 확인용 DB와 공개 DB를 따로 두고, 승인 때 확인용 DB를 공개로 승격**: 승인이 빠릅니다. 대신 확인하는 동안 공개 앱에 들어온 데이터가 사라지거나, 두 DB를 합쳐야 합니다.
- **C. 버전별 복제**: 확인용 배포 때 공개 DB를 복제해 테스트하고, 승인 때 공개 DB 최신본을 다시 복제해 마이그레이션한 뒤 전환합니다. 데이터를 합치지 않고 항상 공개 데이터를 기준으로 하며, 실패해도 공개 DB를 건드리지 않습니다. 대신 승인 때 이전 버전의 쓰기를 잠깐 막고, 승인이 비동기 작업이 됩니다.

## 결정

접속은 **선택지 3**, 데이터는 **C(버전별 복제)**를 채택합니다(사용자 결정 2026-10-28, Jira 댓글).

- 방법 2는 프록시를 만드는 비용과 장애 책임이 크고, 방법 3은 비밀값 없이 AWS가 인증을 맡습니다. 감사는 플랫폼 SQL 콘솔 기록과 pgaudit로 나눠 합니다.
- A는 심사 원칙(승인 전에는 공개에 영향이 없음)을 깨고, B는 공개 데이터가 사라집니다. C는 쓰기 잠금(1분 안팎, 읽기는 계속)을 감수하면 공개 데이터를 늘 지킵니다. 사용자가 잠금에 동의했습니다.

### 1. 격리 단위: 앱·버전마다 DB 하나

같은 RDS 인스턴스에 플랫폼 DB(`gscode`)와 나란히 **앱 DB를 버전마다 하나씩** 둡니다. 스키마 단위(한 DB에 앱마다 스키마)는 쓰지 않습니다.

| 기준 | DB 단위 | 스키마 단위 |
| --- | --- | --- |
| 복제 | `pg_dump` → 새 DB에 `pg_restore`. 이름을 바꿀 것이 없음 | 같은 DB 안에 복원하려면 스키마 이름을 바꿔야 하는데 `pg_restore`에 그 기능이 없음 |
| 경계 | `CONNECT` 권한이 DB마다 있어 다른 앱·플랫폼 DB에 접속 자체가 안 됨 | 같은 DB에 접속하므로 다른 앱의 스키마·테이블 이름이 카탈로그로 보임 |
| 앱 코드 | 기본 스키마 `public`을 그대로 씀. 설정 없음 | 앱마다 `currentSchema`·Flyway·Hibernate 스키마 설정이 필요 |
| 백업·삭제 | DB 전체 `pg_dump`, `DROP DATABASE … WITH (FORCE)` | 스키마 덤프·`DROP SCHEMA … CASCADE` |
| 비용 | DB마다 카탈로그 약 8MB, 앱마다 동시에 최대 4개(공개·테스트·전환 중 새 복제본·백업 전 이전 DB) | 거의 없음 |

- **이름**: `app_{프로젝트 ID}_{app_database_id}`입니다. 어떤 DB가 어느 환경·release·공개 요청의 것인지는 새 테이블 `app_database`(아래 「스키마 후보」)에 둡니다. 이름에 뜻을 담지 않아 같은 일을 다시 해도 겹치지 않습니다.
- **공개 DB**: 공개 주소의 pod가 쓰는 DB. 공개 승인 때 만들고, 다음 공개 승인이나 롤백 때 백업한 뒤 지웁니다.
- **테스트 DB**: 확인용 pod가 쓰는 DB. 확인용 배포 때마다 새로 만들고(사용자 결정 2026-10-28), 다음 확인용 배포나 공개 승인 뒤에 지웁니다. 백업하지 않습니다.

### 2. 계정과 권한

앱마다 로그인 계정 넷(제한·관리 × 공개·확인용)과 쓰기 묶음 역할 둘을 둡니다(사용자 결정 2026-10-28). 확인용 pod와 그 마이그레이션은 **심사 전 코드**이므로 공개 DB에 접속할 수 없어야 하는데, IAM 토큰은 DB가 아니라 DB 사용자 단위로 발급되기 때문입니다.

| 역할 (앱 ID 12) | 로그인 | 접속할 수 있는 DB | 권한 | 쓰는 곳 |
| --- | --- | --- | --- | --- |
| `app-12.prod-rw` | ✔ | 공개 DB | `SELECT` + 쓰기 묶음 | 공개 pod, 제작자 SQL 콘솔(공개) |
| `app-12.prod-admin` | ✔ | 공개 DB | 객체 소유자(모든 권한) | 공개 마이그레이션 Job, 관리자 SQL 콘솔(공개), 복제·백업 |
| `app-12.dev-rw` | ✔ | 테스트 DB | `SELECT` + 쓰기 묶음 | 확인용 pod, 제작자 SQL 콘솔(테스트) |
| `app-12.dev-admin` | ✔ | 테스트 DB | 객체 소유자(모든 권한) | 확인용 마이그레이션 Job, 관리자 SQL 콘솔(테스트), 복제 대상 |
| `app-12.prod-write`, `app-12.dev-write` | | | `INSERT`·`UPDATE`·`DELETE`, 시퀀스 `USAGE` | 쓰기 잠금 때 공개 쪽 묶음을 `prod-rw`에서 뺌 |

- **제한 계정은 DML만**입니다. `TRUNCATE`, DDL, `CREATE`(스키마), `TEMP`를 주지 않습니다.
- **관리 계정은 그 앱 DB의 모든 권한**입니다. 스키마 `public`과 그 안의 객체를 소유하고 DB의 `CREATE`·`TEMP`를 가집니다. 다른 DB나 역할을 만들 수는 없습니다.
- 역할 이름 `<Namespace>.<ServiceAccount>`는 IAM 정책 변수로 만들기 위한 것입니다(아래 3). SQL에서는 큰따옴표로 감쌉니다.

#### DB 제공 계정과 PUBLIC 회수

- 배포 플랫폼은 마스터 계정 대신 **DB 제공 계정 `gscode_app_provisioner`**(`CREATEDB`, `CREATEROLE`, `pg_signal_backend`)로 DB와 역할을 만들고 지웁니다. PostgreSQL 16에서 `CREATEROLE` 계정은 자기가 만든 역할만 관리할 수 있어 플랫폼 계정(`gscode_app`, 마스터)을 건드릴 수 없습니다. 만든 역할에게 스키마 소유를 넘기려면 그 역할로 `SET ROLE`할 수 있어야 하므로 `ALTER ROLE gscode_app_provisioner SET createrole_self_grant = 'set'`을 둡니다. 이 계정의 비밀번호는 다른 플랫폼 비밀값처럼 Parameter Store → External Secrets로 넣습니다([ADR 0023](0023-platform-ci-gitlab-runner-gitops.md)).
- 플랫폼 DB와 기본 DB에서 **PUBLIC의 `CONNECT`를 회수**합니다(사람이 한 번 적용). 앱 역할이 플랫폼 DB에 접속하지 못합니다.

```sql
REVOKE CONNECT, TEMP ON DATABASE gscode FROM PUBLIC;
REVOKE CONNECT, TEMP ON DATABASE postgres FROM PUBLIC;
GRANT CONNECT ON DATABASE gscode TO gscode_app;  -- 플랫폼 앱 계정은 그대로 접속
```

#### 앱 DB를 만들 때 (DB 제공 계정)

```sql
-- 처음 한 번: 역할 (공개 쪽 예. 확인용은 prod → dev)
CREATE ROLE "app-12.prod-admin" LOGIN CONNECTION LIMIT 4;
CREATE ROLE "app-12.prod-rw"    LOGIN CONNECTION LIMIT 8;
CREATE ROLE "app-12.prod-write" NOLOGIN;
GRANT "app-12.prod-write" TO "app-12.prod-rw";
GRANT rds_iam TO "app-12.prod-admin", "app-12.prod-rw";  -- 운영만. 로컬은 비밀번호

-- DB마다
CREATE DATABASE app_12_57 OWNER gscode_app_provisioner;
REVOKE ALL ON DATABASE app_12_57 FROM PUBLIC;
GRANT CONNECT, CREATE, TEMP ON DATABASE app_12_57 TO "app-12.prod-admin";
GRANT CONNECT ON DATABASE app_12_57 TO "app-12.prod-rw";
-- app_12_57에 접속해서
ALTER SCHEMA public OWNER TO "app-12.prod-admin";
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO "app-12.prod-rw", "app-12.prod-write";
-- 관리 계정으로 접속해서(마이그레이션이 만드는 객체에 자동 적용)
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT ON TABLES TO "app-12.prod-rw";
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT INSERT, UPDATE, DELETE ON TABLES TO "app-12.prod-write";
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO "app-12.prod-write";
```

- 기본 권한(`ALTER DEFAULT PRIVILEGES`)은 DB마다 따로라서, 복제한 DB에도 다시 적용하고 이미 있는 객체에는 `GRANT … ON ALL TABLES/SEQUENCES IN SCHEMA public`을 함께 실행합니다.
- 앱 DB를 지울 때는 `DROP DATABASE … WITH (FORCE)`, 앱을 폐기할 때는 역할도 지웁니다.

### 3. 접속: RDS IAM 인증 + EKS Pod Identity

- **공용 IAM 역할 하나**(`gscode-app-db-connect`)를 둡니다. 앱마다 역할을 만들지 않습니다. Pod Identity가 넣는 세션 태그(`kubernetes-namespace`, `kubernetes-service-account`)로 **자기 Namespace·ServiceAccount 이름과 같은 DB 사용자에만** `rds-db:connect`를 허용합니다.

```json
{
  "Version": "2012-10-17",
  "Statement": [{
    "Effect": "Allow",
    "Action": "rds-db:connect",
    "Resource": "arn:aws:rds-db:ap-northeast-2:<계정>:dbuser:<RDS 리소스 ID>/${aws:PrincipalTag/kubernetes-namespace}.${aws:PrincipalTag/kubernetes-service-account}",
    "Condition": {
      "StringLike": { "aws:PrincipalTag/kubernetes-namespace": "app-*" },
      "StringEquals": { "aws:PrincipalTag/eks-cluster-name": "<클러스터>" }
    }
  }]
}
```

- 신뢰 정책은 `pods.eks.amazonaws.com`의 `sts:AssumeRole`·`sts:TagSession`만 허용합니다.
- 앱 Namespace(`app-{프로젝트 ID}`)마다 ServiceAccount `prod-rw`·`prod-admin`·`dev-rw`·`dev-admin`을 앱 차트가 만들고, 배포 플랫폼이 각 ServiceAccount에 Pod Identity 연결(EKS API `CreatePodIdentityAssociation`)을 만듭니다. 앱 Namespace에 ServiceAccount를 만들 수 있는 것은 Argo CD(배포 정의 저장소)뿐입니다.
- **배포 플랫폼 역할**에 더하는 권한은 Pod Identity 연결 생성·삭제·조회(클러스터 ARN 조건)와 공용 역할의 `iam:PassRole`(`iam:PassedToService = pods.eks.amazonaws.com`), SQL 콘솔·복제·백업을 위한 `rds-db:connect`(`dbuser:<RDS 리소스 ID>/app-*`)뿐입니다. 역할·정책을 만드는 권한은 주지 않습니다.
- **운영 관리 역할**에는 폐기 백업용으로 `dbuser:<RDS 리소스 ID>/app-*.prod-admin`만 줍니다.
- 앱 pod는 `automountServiceAccountToken: false`입니다([ADR 0034](0034-app-env-parameter-store-external-secrets.md)). Pod Identity는 웹훅이 따로 투영 토큰을 넣으므로 그대로 동작할 것으로 보지만, 차트 작업에서 확인합니다.
- **이미 맺은 연결은 토큰이 만료돼도 유지**됩니다. 토큰은 새 연결을 맺을 때만 씁니다. IAM 인증은 SSL이 필요하므로 `sslmode=require` 이상입니다.

#### 앱이 받는 값

앱은 **aws-advanced-jdbc-wrapper**(AWS JDBC Wrapper, IAM 플러그인)를 씁니다. 배포 플랫폼이 release `values.yaml`에 DB 이름과 환경만 적고, 앱 차트가 환경 변수로 넣습니다. 비밀값은 없습니다.

| 이름 | 확인용 pod 예 | 비고 |
| --- | --- | --- |
| `SPRING_DATASOURCE_URL` | `jdbc:aws-wrapper:postgresql://<RDS>:5432/app_12_58?wrapperPlugins=iam&sslmode=require` | 로컬은 `wrapperPlugins=` 없이 |
| `SPRING_DATASOURCE_USERNAME` | `app-12.dev-rw` | ServiceAccount와 같은 이름 |
| `SPRING_DATASOURCE_PASSWORD` | (운영은 넣지 않음) | 로컬 E2E만 |
| `SPRING_FLYWAY_ENABLED` | `false` | 앱 기동 때 마이그레이션하지 않음 |
| `GSCODE_DB_MIGRATE_ONLY` | (마이그레이션 Job만 `true`) | 아래 4 |

- [ADR 0034](0034-app-env-parameter-store-external-secrets.md)가 예약한 `SPRING_`·`GSCODE_` 접두어 안의 이름이라 현업자가 등록한 환경 변수와 겹치지 않습니다. 0034가 미리 막아 둔 `DB_HOST`·`DB_USER`는 **쓰지 않지만 예약은 그대로 둡니다**. 플랫폼이 넣는 이름은 Spring Boot 표준 이름 하나로 정하고, 현업자가 같은 뜻의 다른 이름으로 다른 DB를 가리키는 것을 막기 위해서입니다.
- 드라이버 클래스(`software.amazon.jdbc.Driver`)와 연결 풀 크기는 템플릿 `application.yaml`에 고정합니다.

### 4. 마이그레이션

- **Flyway만** 씁니다. 앱 기동 때 돌리지 않고(`spring.flyway.enabled=false`), Hibernate `ddl-auto`는 `none` 또는 `validate`만 씁니다.
- 플랫폼이 **같은 이미지로 「마이그레이션만 하는 Job」**을 **관리 계정**(확인용은 `dev-admin`, 공개는 `prod-admin` ServiceAccount)으로 실행합니다. 앱 차트에 Argo CD **PreSync 훅 Job**으로 두어, Deployment를 바꾸기 전에 끝나게 합니다. 실패하면 동기화가 실패하고 Deployment는 바뀌지 않습니다. 플랫폼이 클러스터에 직접 Job을 만들지 않으므로 [ADR 0014](0014-gitops-deploy-repo-argocd.md)(배포 정의 커밋 → Argo CD)를 그대로 따릅니다.
  - Job은 `GSCODE_DB_MIGRATE_ONLY=true`로 템플릿의 마이그레이션 전용 진입점(웹 서버·스케줄러 없이 DataSource와 Flyway만 띄우고 종료 코드를 남김)을 실행합니다. `backoffLimit: 0`, `activeDeadlineSeconds: 600`입니다.
  - PreSync 훅은 동기화마다 돌지만, 적용할 마이그레이션이 없으면 아무것도 하지 않습니다(환경 변수 변경·실행 정지 때도 같음).
- **실패한 마이그레이션은 롤백됩니다.** PostgreSQL은 DDL도 트랜잭션으로 처리합니다. Flyway는 기본값으로 스크립트마다 트랜잭션을 쓰므로 **`spring.flyway.group=true`로 대기 중인 마이그레이션 전체를 한 트랜잭션**으로 묶습니다. 셋 중 둘째가 실패해도 첫째까지 되돌아갑니다. `mixed=false`, `out-of-order=false`, `clean-disabled=true`, `validate-on-migrate=true`입니다.
- **트랜잭션 밖에서 도는 문장은 가드레일 규칙으로 금지**합니다. `CREATE/DROP INDEX CONCURRENTLY`, `REINDEX CONCURRENTLY`, `VACUUM`, `CREATE/DROP DATABASE`, `ALTER SYSTEM`, 트랜잭션 제어(`BEGIN`, `COMMIT`, `ROLLBACK`), 스크립트 설정 `executeInTransaction=false`, Java 마이그레이션입니다. 마이그레이션은 `src/main/resources/db/migration/V*__*.sql`만 둡니다. 복제본은 다른 연결이 없어 `CONCURRENTLY`가 필요 없습니다.
- 확인용 배포가 테스트 DB를 매번 새로 복제하므로, 아직 공개하지 않은 마이그레이션 파일은 고쳐도 체크섬 오류가 나지 않습니다. **이미 공개된 마이그레이션 파일을 고치면** 다음 배포에서 검증이 실패합니다. 가드레일이 로컬 검사에서 미리 알립니다(공개 DB의 `flyway_schema_history`와 비교).

### 5. 복제와 쓰기 잠금

#### 복제

- `CREATE DATABASE … TEMPLATE`은 원본 DB에 다른 연결이 있으면 실패하므로 쓰지 않습니다(공개 pod가 늘 연결돼 있음). **`pg_dump -Fc | pg_restore`**로 복제합니다.
- 배포 플랫폼이 PostgreSQL 16 클라이언트 도구로 직접 실행합니다(운영 관리 이미지와 같은 방식). 원본은 원본 관리 계정, 대상은 대상 관리 계정으로 IAM 토큰을 만들어 접속합니다.
- 옵션은 `pg_dump --no-owner --no-privileges`, `pg_restore --no-owner --no-privileges --role=<대상 관리 계정> --exit-on-error --single-transaction`입니다. 복원 뒤 권한(2의 `GRANT`·기본 권한)을 다시 적용합니다.
- `pg_dump`는 스냅샷 하나로 읽어 일관됩니다. 확인용 배포는 잠그지 않고 복제합니다.

#### 쓰기 잠금 (공개 승인·롤백 때만)

- **잠금**: `REVOKE "app-12.prod-write" FROM "app-12.prod-rw"`. 역할 소속은 열린 세션에도 다음 문장부터 적용되므로 연결을 끊지 않아도 쓰기가 막히고 읽기는 계속됩니다. 이미 시작한 쓰기 트랜잭션은 10초까지 기다린 뒤 그 세션만 끊습니다(`pg_terminate_backend`).
- 그동안 공개 앱은 **읽기 전용으로 응답**합니다. 저장하려는 사용자는 권한 오류(`42501`)를 받습니다. 템플릿의 공통 오류 처리가 이를 「잠시 뒤 다시 시도해 주세요」로 바꿔 보여 줍니다.
- 플랫폼 SQL 콘솔은 전환 중인 앱의 공개 DB에 쓰기 문장을 받지 않습니다(관리 계정 포함).
- **해제**: 이전 공개 DB에서 `prod-rw`의 `CONNECT`를 회수하고 그 세션을 끊은 뒤 `GRANT "app-12.prod-write" TO "app-12.prod-rw"`. 이전 pod가 이전 DB에 쓰는 일을 막고 나서 풉니다.
- 잠금 시간은 복제 + 마이그레이션 + pod 재시작 + 주소 전환입니다. 작은 DB(수백 MB 이하)는 1분 안팎으로 봅니다. 공개 DB가 1GiB를 넘으면 승인 화면에 「쓰기 잠금이 길어질 수 있음」을 보여 주고, 단계마다 제한 시간(복제 10분, 마이그레이션 10분, 재시작 10분)을 넘으면 실패로 처리합니다.

### 6. 흐름

#### 확인용 배포: 첫 공개 전

```mermaid
sequenceDiagram
  participant J as Jenkins
  participant P as 배포 플랫폼
  participant DB as RDS
  participant G as 배포 정의 저장소
  participant A as Argo CD
  J->>P: HOOK-01 빌드 성공(이미지)
  P->>DB: 빈 테스트 DB app_12_58 만들기, 권한 적용
  P->>G: release 추가(db: app_12_58, env: dev) + routing dev
  A->>A: PreSync 마이그레이션 Job(dev-admin)
  A->>A: 확인용 pod(dev-rw) 기동
  P->>DB: 이전 테스트 DB 지우기(백업 없음)
```

- HOOK-01은 이미지를 기록하고 곧바로 응답합니다. DB 만들기·커밋은 비동기로 하고 `develop_deploy_status`는 `DEPLOYING`입니다. DB 준비가 실패하면 `FAILED`와 실패 사유(DEP-09 플랫폼 쪽 실패)를 남깁니다.
- 마이그레이션 Job이 실패하면 release가 동기화 실패이므로 DEP-06이 실패로 보고, 플랫폼은 Argo CD에서 그 Job의 로그를 읽어 실패 사유에 보여 줍니다.

#### 확인용 배포: 공개 중인 앱 업데이트

```mermaid
sequenceDiagram
  participant P as 배포 플랫폼
  participant PUB as 공개 DB app_12_57
  participant T as 새 테스트 DB app_12_59
  participant A as Argo CD
  P->>T: 만들기
  PUB-->>T: pg_dump | pg_restore (잠금 없음)
  P->>A: release 커밋(db: app_12_59, env: dev)
  A->>T: PreSync 마이그레이션 Job(dev-admin)
  A->>A: 확인용 pod(dev-rw)
  P->>P: 이전 테스트 DB 지우기
```

- **확인용 배포를 할 때마다 테스트 DB를 공개 DB 최신본으로 새로 만듭니다**(첫 공개 전이면 빈 DB). 이전 확인용 배포에서 넣은 테스트 데이터는 사라집니다. 포털의 확인용 배포 요청 화면과 MCP `request_dev_deploy` 설명에 「확인용 배포마다 테스트 DB를 공개 데이터로 새로 만듭니다. 지금 테스트 DB에 넣은 데이터는 지워집니다」를 보여 줍니다(사용자 결정 2026-10-28).
- 테스트 DB에는 공개 데이터의 사본이 들어갑니다. 권한은 공개 DB와 같은 앱 담당자에게만 있고, 승인자·관리자만 추가로 볼 수 있습니다.

#### 공개 승인 전환

```mermaid
sequenceDiagram
  participant R as 승인자
  participant P as 배포 플랫폼
  participant OLD as 이전 공개 DB app_12_57
  participant NEW as 새 공개 DB app_12_60
  participant A as Argo CD
  R->>P: APR-03 승인 → 202, 상태 PROMOTING
  P->>OLD: 1. 쓰기 잠금(읽기는 계속)
  P->>NEW: 2. 만들기, OLD를 pg_dump | pg_restore
  P->>A: 3·4. 심사한 release 커밋(db: app_12_60, env: prod)
  A->>NEW: PreSync 마이그레이션 Job(prod-admin)
  A->>A: 같은 이미지 pod 재시작(prod-rw), Healthy
  P->>A: 5. routing prod 전환, 이전 공개 release 삭제
  P->>OLD: CONNECT 회수 → 쓰기 잠금 해제
  P->>P: 상태 APPROVED, 알림
  P->>OLD: 6. S3 백업·검증 → 삭제. 테스트 DB 삭제
```

- **승인은 비동기 전환 작업**입니다. 앱 DB가 없는 앱은 지금처럼 즉시 승격합니다([ADR 0011](0011-promote-dev-pod-on-approval.md)).
- **같은 이미지로 pod를 다시 시작하는 이유**: 심사한 pod는 테스트 DB에 붙어 있었습니다. 다시 시작해 (1) 접속 계정을 확인용(`dev-rw`)에서 공개(`prod-rw`)로 바꾸고 (2) 테스트 데이터로 채운 앱 안의 캐시·세션을 비웁니다. 이미지는 그대로라 심사한 코드가 공개됩니다. 재시작하는 동안 공개 주소는 이전 버전 pod가 **읽기 전용으로** 응답하고, 확인용 주소는 롤링 재시작이라 테스트 DB에 붙은 pod와 새 pod가 잠깐 섞여 응답합니다.
- 전환 뒤 확인용 주소도 승격한 release를 가리키므로([ADR 0014](0014-gitops-deploy-repo-argocd.md)) 확인용 주소에서는 공개 데이터가 보입니다.
- 이전 공개 DB의 백업은 [ADR 0033](0033-two-stage-inactive-cleanup.md)과 같은 S3 운영 관리 버킷 `backup/{프로젝트 ID}/db/{DB 이름}.dump`에 두고 `pg_restore --list`로 검증한 뒤 지웁니다. 버킷 수명 주기가 만든 날 + 90일에 지웁니다. 백업이 실패하면 DB를 지우지 않고 다음 정리 배치가 다시 시도합니다(공개에는 영향 없음).
- **중단 복구**: 단계는 `publish_request`에 기록합니다. 플랫폼이 다시 뜨면 주소 전환(5) 전이면 실패 처리 쪽으로, 뒤면 해제·정리 쪽으로 이어 갑니다.

#### 실패 처리

복제(2), 마이그레이션(3), 재시작 뒤 Healthy(4) 중 하나가 실패하거나 제한 시간을 넘으면 다음을 합니다.

1. release 커밋을 되돌립니다(커밋했으면). 심사한 pod는 테스트 DB·`dev-rw`로 돌아가거나 아예 바뀌지 않습니다.
2. 새 복제본을 지웁니다.
3. 쓰기 잠금을 풉니다. **공개 pod와 공개 DB, 확인용 pod와 테스트 DB는 모두 그대로**입니다. 테스트 DB를 덮어쓰지 않고 별도 복제본에 마이그레이션했기 때문입니다.
4. 공개 요청을 `PROMOTION_FAILED`(가칭)로 끝내고 실패 단계와 오류(마이그레이션 로그 끝 100줄, 비밀값 가림)를 남깁니다.
5. 요청자·승인자에게 알립니다. 앱 상세와 승인 상세에 **「승인되었으나 마이그레이션 실패로 거부됨」**(재시작 실패면 「… 새 버전 기동 실패로 거부됨」)을 보여 줍니다.

제작자는 고친 뒤 확인용 배포부터 다시 해 공개 요청을 새로 올립니다. 같은 요청을 다시 시도하지 않습니다. 승인 뒤 공개 DB에 새 데이터가 들어와 실패한 원인(예: 제약 위반)이 바뀌었을 수 있고, 다시 심사해야 하기 때문입니다.

#### 롤백 (DEP-13)

```mermaid
sequenceDiagram
  participant U as 담당자·관리자
  participant P as 배포 플랫폼
  participant CUR as 현재 공개 DB
  participant S3 as S3 백업
  participant RB as 복원 DB
  U->>P: 버전 고르기, 「그 뒤 데이터가 사라짐」 확인
  P->>CUR: 쓰기 잠금
  S3-->>RB: 그 버전이 쓰던 DB 백업을 pg_restore
  P->>P: 그 버전 이미지 release(db: 복원 DB, prod)
  P->>P: routing prod 전환 → 잠금 해제
  P->>CUR: S3 백업 → 삭제
```

- 이전 이미지는 이전 스키마만 알기 때문에 **그 버전이 쓰던 DB 백업으로 되돌립니다**. 그 버전이 교체된 시점 뒤에 들어온 데이터는 사라집니다(현재 DB는 백업해 두므로 관리자가 손으로 옮길 수 있음). 화면은 이를 확인받고, 데이터를 지키려면 고친 버전을 새로 공개(앞으로 고치기)하라고 권합니다.
- 고를 수 있는 버전은 「최근 5개 정상 버전」 중 **DB 백업이 남은(90일 이내)** 것뿐입니다.

#### 폐기

```mermaid
sequenceDiagram
  participant O as 운영 관리
  participant PUB as 공개 DB
  participant S3 as S3
  participant P as 배포 플랫폼
  O->>PUB: 사전 점검·pg_dump(prod-admin)
  O->>S3: backup/{프로젝트 ID}/{시각}.dump, 검증
  O->>P: INT-04 실행 자원 제거
  O->>P: 앱 DB 삭제(내부 API): 모든 앱 DB, 역할 6개, Pod Identity 연결
```

- 백업 대상은 **공개 DB 하나**입니다. 테스트 DB는 백업하지 않습니다. 공개한 적이 없으면 백업 대상이 없습니다.
- 중지(STOPPED)는 DB를 그대로 둡니다. pod가 0개이고 SQL 콘솔은 앱 상태로 막으므로 따로 권한을 바꾸지 않습니다. 재시작도 DB를 바꾸지 않습니다.

### 7. 연결 수

- 운영 RDS `db.t4g.small`의 `max_connections`는 기본식으로 **약 190**입니다(적용 뒤 `SHOW max_connections`로 확인).

| 몫 | 연결 수 |
| --- | --- |
| RDS 예약(`rdsadmin`, superuser 예약) | 약 5 |
| 플랫폼 앱(인증·배포·운영 관리, 풀 기본 10 × 3 + 여유) | 40 |
| 플랫폼의 앱 DB 작업(DB 제공, 복제·백업, SQL 콘솔) | 10 |
| **사용자 앱** | **약 135** |

- **템플릿 연결 풀**: `maximum-pool-size: 3`, `minimum-idle: 1`, `idle-timeout: 5m`, `connection-timeout: 5s`. 한가한 앱은 pod마다 연결 하나입니다.
- **역할별 `CONNECTION LIMIT`**: `prod-rw` 8(pod 3 + 재시작 중 새 pod 3 + 콘솔 1 + 여유 1), `dev-rw` 5, `prod-admin`·`dev-admin` 각 4(마이그레이션 2 + 콘솔 1 + 덤프 1). 관리자가 복제 수를 올리면(OPS-08) 플랫폼이 `prod-rw` 한도를 `6 × 복제 수 + 2`로 함께 올립니다.
- 앱마다 평소 2개(공개·확인용 pod 각 1), 최대 21개입니다. 135개면 평소 약 60개 앱, 모두 바쁠 때 약 20개 앱입니다. CloudWatch `DatabaseConnections`가 150(80%)을 넘으면 관리자에게 알립니다. 부족해지면 인스턴스를 `db.t4g.medium`(약 400)으로 올리는 것을 먼저 검토합니다(RDS Proxy는 비용이 더 큼).

### 8. 감사

- **플랫폼 SQL 콘솔**: 실행한 사람·시각·앱·환경·DB·계정 종류·문장 원문·읽기/쓰기·처리 행 수·소요 시간·결과(SQLSTATE)·IP를 플랫폼 DB(`app_sql_audit`, 가칭)에 남깁니다. 1년 보관하고 수정·삭제 API를 두지 않습니다(#120 감사 로그와 같은 기준).
- **pgaudit**: RDS 파라미터 그룹에 `shared_preload_libraries = pg_stat_statements,pgaudit`, `pgaudit.role = rds_pgaudit`, `pgaudit.log = none`(전체), `pgaudit.log_parameter = off`(값의 개인정보를 로그에 남기지 않음)를 둡니다. 역할별로 관리 계정은 `ddl, write, role`, 제한 계정은 `ddl, role`입니다. 앱 pod의 일상 DML은 양이 많아 남기지 않고, 권한 오류는 PostgreSQL 기본 오류 로그로 남습니다.
- RDS의 `postgresql` 로그를 CloudWatch Logs로 내보내 30일 보관합니다(1년 보관은 #120에서 정함).

### 9. 로컬 E2E

로컬(Docker Desktop Kubernetes, 루트 compose PostgreSQL)에는 IAM이 없습니다.

- 배포 플랫폼은 접속 자격을 `AppDbCredentials` 인터페이스로 다룹니다. 운영은 `IamAppDbCredentials`(RDS 토큰), 로컬은 `PasswordAppDbCredentials`입니다. 로컬 비밀번호는 로컬 전용 키로 역할 이름의 HMAC을 만들어 쓰므로 저장할 곳이 없습니다(`APP_DB_LOCAL_PASSWORD_KEY`).
- 로컬은 역할을 `WITH PASSWORD`로 만들고 `rds_iam`을 주지 않습니다. 앱 Namespace에 Secret `app-db-<env>`를 kubectl로 쓰고(ADR 0034의 `KubectlAppEnvStore`와 같은 방식), 앱 차트가 `SPRING_DATASOURCE_PASSWORD`로 넣습니다. URL은 `wrapperPlugins` 없이 `host.docker.internal`을 가리킵니다. Pod Identity 연결은 만들지 않습니다.
- 로컬에서 배포 백엔드를 띄우는 PC에 PostgreSQL 16 클라이언트 도구(`pg_dump`, `pg_restore`)가 있어야 합니다. [로컬 통합 테스트](../../03-conventions/local-e2e.md)에 적습니다.

### 10. 포털 SQL 콘솔

pod 밖에서 SQL을 실행하는 길은 플랫폼 콘솔 하나입니다. 플랫폼은 **해당 계정으로 직접 로그인**합니다. 공용 관리 계정으로 접속한 뒤 `SET ROLE`로 바꾸는 방식은 쓰지 않습니다. 실행할 문장이 `RESET ROLE`로 권한을 되돌릴 수 있기 때문입니다.

| 쓰는 사람 | 화면 | 계정 | DB |
| --- | --- | --- | --- |
| 담당 현업자 | 배포 포털 앱 상세(PRJ-03)의 「앱 DB」 카드. 환경 변수 카드(`AppEnvSection`)와 같은 자리·모양 | 제한 계정(`dev-rw`/`prod-rw`, DML만) | 테스트 DB / 공개 DB 중 선택 |
| 관리자 | 운영 관리 **서비스 상세**(`/services/:projectId`)의 「앱 DB」 영역 | 관리 계정(`dev-admin`/`prod-admin`, 모든 권한) | 테스트 DB / 공개 DB 중 선택 |

- 관리자 콘솔을 운영 관리 서비스 상세에 두는 이유: 관리자 앱 관리가 운영 관리(`/apps`, S15P31A406-306)로 옮겨졌고, 앱 하나의 헬스·지표·정리 이력을 보는 화면이 서비스 상세입니다. `/apps`는 목록이라 앱 하나의 작업을 두기 어렵습니다. 배포 포털 앱 상세는 지금처럼 관리자를 운영 관리로 보냅니다.
- API는 배포 플랫폼에 둡니다(앱 DB를 만드는 쪽). 운영 관리 주소(`admin.gscode.co.kr`)의 `/api/v1/admin/projects`는 이미 배포 플랫폼 백엔드로 가므로(S15P31A406-306) 관리자 API를 그 아래에 두면 라우팅을 바꾸지 않습니다.

#### 안전장치

- **한 번에 한 문장**: 확장 쿼리 프로토콜(`PreparedStatement`)로 실행합니다. PostgreSQL이 여러 문장을 거절합니다. 트랜잭션 제어(`BEGIN`, `COMMIT`, `ROLLBACK`, `SAVEPOINT`), `SET`·`RESET`, `SET ROLE`·`SET SESSION AUTHORIZATION`, `COPY`, `LISTEN`·`NOTIFY`, `DO`로 시작하는 문장은 실행 전에 거절합니다.
- **요청마다 새 연결, 한 트랜잭션**: 연결을 재사용하지 않으므로 세션 설정이 남지 않습니다. 같은 사람이 같은 앱에 동시에 하나만 실행합니다.
- **실행 시간**: `SET LOCAL statement_timeout` 제작자 10초, 관리자 60초. `lock_timeout` 3초.
- **결과**: 최대 500행(`setMaxRows`), 셀 값 1,000자에서 자름, 응답 2MB. 잘렸으면 `truncated: true`.
- **공개 DB 쓰기 확인**: 공개 DB에는 먼저 `READ ONLY` 트랜잭션으로 실행합니다. 쓰기 문장이면 PostgreSQL이 `25006`으로 거절하므로, API는 실행하지 않고 「확인 필요」(409)로 답하고 화면이 확인 창(앱 이름 입력)을 띄웁니다. 확인하면 `confirmWrite: true`로 다시 보냅니다. 문장을 해석하지 않고 DB가 판정합니다. 테스트 DB는 확인 창 없이 실행합니다.
- 관리자가 공개 DB에 DDL을 실행하면 Flyway 기록과 어긋나 다음 마이그레이션이 실패할 수 있습니다. 확인 창에 이를 적고, 비상 조치에만 쓰게 합니다.
- **막는 때**: 앱이 중지·폐기됐거나 DB가 없으면 실행하지 않습니다. 공개 승인 전환 중에는 공개 DB에 읽기만 됩니다.

#### API (번호는 구현 MR에서 [API 명세](../api-spec.md)에 더함)

| ID | 이름 | 메서드·경로 | 권한 | MCP |
| --- | --- | --- | --- | --- |
| ADB-01 | 앱 DB 상태 | `GET /api/v1/projects/{projectId}/database` | 소유자, 관리자 | `get_app_database`(`@McpApi`) |
| ADB-02 | 앱 DB 테이블·컬럼 목록 | `GET /api/v1/projects/{projectId}/database/{env}/tables` | 소유자, 관리자 | `get_app_database_tables`(`@McpApi`) |
| SQL-01 | SQL 실행(담당자, 제한 계정) | `POST /api/v1/projects/{projectId}/database/{env}/query` | 소유자 | `@McpExcluded` |
| SQL-02 | SQL 실행(관리자, 관리 계정) | `POST /api/v1/admin/projects/{projectId}/database/{env}/query` | 관리자 | `@McpExcluded`(관리자 API) |
| SQL-03 | SQL 실행 기록 | `GET /api/v1/projects/{projectId}/database/query-logs?env={}&page={}&size={}` | 소유자, 관리자 | `@McpExcluded` |

- `env`는 `dev`(테스트 DB) 또는 `prod`(공개 DB)입니다. ADB-01은 환경별 DB 유무·크기·Flyway 적용 버전·전환 중 여부를 주고, DB 이름·호스트는 주지 않습니다.
- **SQL 실행은 MCP로 열지 않습니다(조회만도 열지 않음).** 테스트 DB도 공개 데이터의 사본이라 결과에 개인정보가 들어갈 수 있고, 결과가 AI 대화(외부 모델)로 나가면 되돌릴 수 없습니다. 데이터 안의 문자열이 AI에게 지시처럼 읽힐 수도 있습니다. AI가 코드를 쓰는 데 필요한 것은 스키마이므로 테이블·컬럼 이름과 타입(ADB-02)만 엽니다. SQL-03도 문장 원문에 값이 들어갈 수 있어 닫습니다.

### 11. 데이터 소스 `PRIVATE_APP_TABLE`과 앱 타입 `FE_BE_DB`

- **테스트 DB는 확인용 배포 요청 파라미터로 켭니다**(사용자 결정 2026-10-28). 확인용 배포 요청(DEP-01, MCP `request_dev_deploy`)에 `appDatabase: true`를 보내면, 배포 플랫폼이 그 앱의 `app_data_source`에 데이터 소스 「앱 전용 DB」(`SHARED_RDBMS`, 권한 `PRIVATE_APP_TABLE`, `key` 없음) 행을 `granted_at` 없이 넣고 그 확인용 배포부터 테스트 DB를 만듭니다.
  - 한 번 켜면 계속 켜진 상태입니다. 이후 확인용 배포는 파라미터 없이도 매번 테스트 DB를 새로 복제합니다.
  - 끄기(`appDatabase: false`)는 공개 DB가 없을 때만 받습니다. 공개 DB가 있는 앱의 코드는 DB를 쓰기 때문입니다.
- **테스트용·공개용은 `app_data_source.granted_at`으로 구분합니다.** 데이터 소스를 둘로 나누거나 `key`에 약속된 글자(예: `TEST_DB_CREATION`)를 넣지 않습니다. `key`는 테이블 이름 칸이라 운영 관리 백업·삭제가 테이블 이름으로 읽고, 관리자가 고칠 수 있어 뜻이 조용히 바뀔 수 있기 때문입니다.
  - `granted_at` 없음: 테스트 DB만 만듭니다.
  - 「앱 전용 DB」가 든 공개 요청이 승인되면 `granted_at`을 기록하고 공개 DB를 만듭니다. 공개 요청 화면은 앱에 등록된 데이터 소스를 기본으로 고르므로 자동으로 담기고, 승인자가 이 항목을 심사합니다.
  - 열거형·테이블은 바뀌지 않습니다. 표시 이름만 「앱 전용 테이블」에서 **「앱 전용 DB」**로 바꿉니다.
- 공개 DB가 있는 앱은 공개 요청에서 이 데이터 소스를 뺄 수 없습니다(데이터 삭제는 폐기에서만).
- **`FE_BE_DB`(pod 안 DB)는 새로 만들지 않습니다.** pod에 데이터 볼륨을 두지 않으므로 지원할 수 없습니다. [ADR 0033](0033-two-stage-inactive-cleanup.md)처럼 열거형 값은 지난 기록 때문에 남기고, 이미 있는 행은 `FE_BE`와 같게 다룹니다. ERD 「앱 타입」 표의 설명을 고칩니다. 프로젝트 등록·이관(PROJ-04·10)은 S15P31A406-340부터 `FE_BE_DB`·`FE_ONLY`와 템플릿에 맞지 않는 앱 타입을 ERR-COMMON-01로 거절합니다([API 명세](../api-spec.md), [ERD 「앱 타입」](../erd.md#앱-타입)).
- **운영 관리 백업 대상**(`ops_app_lifecycle.backup_target`, `BackupTarget`)은 `SHARED_DB_TABLES`·`POD_DB`를 **`APP_DB`** 하나로 바꿉니다. 판정은 「`PRIVATE_APP_TABLE` 데이터 소스가 있고 공개 DB가 있음」, 아니면 `NONE`입니다. 운영 관리 기능 명세 미결 13이 이것으로 닫힙니다.

### 12. 운영 관리 폐기 백업·삭제와의 관계 (MR !232, S15P31A406-126)

- 나건우 님 !232(S15P31A406-329)는 운영에서 실제 백업(`OPS_BACKUP_MODE=shared-db`)과 공용 DB 테이블 삭제(`OPS_SHARED_TABLES_MODE=jdbc`)를 켜고 가짜 허용을 끕니다. 이 ADR과 충돌하지 않으므로 **먼저 병합**합니다. 운영의 「앱 전용 테이블」 데이터 소스는 `key`가 비어 있어 그 앱은 폐기 사전 점검에서 멈추고 아무것도 지우지 않습니다(안전한 쪽).
- 이 ADR을 구현하면 앱 데이터는 플랫폼 DB(`gscode`)에 생기지 않습니다. 그래서 **테이블 단위 백업·삭제가 앱 DB 단위로 바뀝니다.**
  - 백업: `SharedDatabaseAppBackup`의 실행·검증·S3 저장·작업별 재사용은 그대로 쓰고, 대상만 「데이터 소스 키의 테이블」에서 「앱의 공개 DB 전체(`pg_dump -Fc -d app_12_60`, `prod-admin` IAM 토큰)」로 바꿉니다. 키 형식(`backup/{프로젝트 ID}/{시각}.dump`)도 그대로입니다.
  - 삭제: `JdbcSharedAppTables`(`gscode` DB의 `DROP TABLE … RESTRICT`)와 `deleteDataVolume`(POD_DB)을 **배포 플랫폼 내부 API 「앱 DB 삭제」**(INT-06, 가칭) 호출로 바꿉니다. DB·역할·Pod Identity 연결을 만든 쪽이 지웁니다. 운영 관리 역할은 `gscode`에서 테이블을 지울 권한이 필요 없어집니다.
  - !232 리뷰의 「앱 전용 테이블이 `gscode_app` 소유인지」 확인은 필요 없어집니다. 앱 테이블이 `gscode`에 생기지 않습니다.
- 겹치는 작업은 아래 「작업 나누기」의 10번으로 묶어 나건우 님과 나눕니다.

## 영향

- **ADR 0011 일부 수정**: 앱 DB가 있는 앱의 승인은 즉시 끝나지 않는 비동기 전환입니다. 승인 API는 202로 답하고, 실패하면 공개 요청이 전환 실패로 끝납니다(승인을 되돌리는 502가 아님). 앱 DB가 없는 앱은 그대로입니다.
- **새 상태**(ERD 변경, 구현 MR에서 `[ERD]`):
  - `publish_request_status`에 `PROMOTING`(승인됨·전환 중), `PROMOTION_FAILED`(승인되었으나 전환 실패로 거부됨)를 더합니다. `uk_publish_request_app_pending`을 `PENDING`·`PROMOTING`으로 넓혀 전환 중에 새 요청을 막습니다.
  - `publish_request`에 전환 단계·오류(`promotion_step`, `promotion_error`)를 더합니다.
  - 새 테이블 `app_database`(앱, 환경, DB 이름, release·공개 요청, 상태, 백업 키, 만든·지운 일시)와 `app_sql_audit`.
  - 운영 관리 함수의 심사 중 판정(`PENDING` → `PENDING`·`PROMOTING`)과 `backup_target`.
- **막는 일**: 전환 중에는 확인용 배포(ERR-DEP-08 확장), 공개 요청 취소, 환경 변수 쓰기(ENV-02~04, release 커밋이 겹침), 운영 관리 중지(심사 취소 단계에서 실패해 다음 날 다시)를 받지 않습니다.
- **알림**: 전환 완료(지금 승인 알림), 전환 실패(요청자·승인자), 이전 DB 백업 실패(관리자).
- **화면**: 승인 상세(APR-02)에 「이번 공개로 적용할 마이그레이션」(테스트 DB와 공개 DB의 `flyway_schema_history` 차이)과 공개 DB 크기, 앱 상세·승인 목록에 전환 중·전환 실패 표시, 확인용 배포 요청의 테스트 DB 안내 문구, 롤백 확인 창, 포털·운영 관리 SQL 콘솔.
- **가드레일 규칙**: 마이그레이션은 Flyway SQL(`V*__*.sql`)만, `ddl-auto`는 `none`·`validate`만, 트랜잭션 밖 문장 금지, 공개된 마이그레이션 수정 금지, `SPRING_DATASOURCE_*`를 코드·설정에 직접 쓰지 않음.
- **템플릿(`fullstack`)**: aws-advanced-jdbc-wrapper(IAM 플러그인, AWS SDK `rds`), Spring Boot 4의 `spring-boot-starter-flyway`·`flyway-database-postgresql`, JPA, 연결 풀 설정, 마이그레이션 전용 진입점, 쓰기 잠금 오류(`42501`) 안내, 로컬 개발용 PostgreSQL. **앱 DB가 없는 앱은 DB 설정 없이 그대로 떠야** 하며 방법은 템플릿 작업에서 정합니다. 새 라이브러리(AWS JDBC Wrapper, Flyway)는 이 ADR로 추가를 결정합니다.
- **앱 차트(`charts/gscode-app`)**: ServiceAccount 4개, DB 환경 변수, PreSync 마이그레이션 Job, 로컬 비밀번호 Secret.
- **인프라(사람이 적용)**: RDS 파라미터 그룹(`pgaudit`, 정적 파라미터라 **재부팅 필요**), `iam_database_authentication_enabled = true`, `postgresql` 로그 내보내기, 공용 IAM 역할·정책, 배포 플랫폼·운영 관리 정책, DB 제공 계정과 PUBLIC 회수 SQL, 연결 수 경보. 저장공간 30GB에 앱 DB와 복제본이 함께 쌓이므로 `max_allocated_storage`(저장공간 자동 확장)를 검토합니다.
- **비용**: IAM 인증·Pod Identity는 무료입니다. CloudWatch Logs 수집·보관과 저장공간 증가분이 듭니다.
- **[ADR 0034](0034-app-env-parameter-store-external-secrets.md)**: 예약 이름 목록은 바꾸지 않습니다. `SPRING_`·`GSCODE_` 아래에 플랫폼이 넣는 이름을 두고, `DB_HOST`·`DB_USER`는 예약만 유지합니다.

### 작업 나누기 (Jira 티켓 후보)

| # | 작업 | 담당 영역 | 먼저 끝나야 하는 것 |
| --- | --- | --- | --- |
| 1 | RDS 파라미터 그룹(pgaudit)·IAM 인증 켜기·로그 내보내기, 공용 IAM 역할(세션 태그 ABAC), 배포 플랫폼·운영 관리 정책, DB 제공 계정·PUBLIC 회수, 연결 수 경보 | 인프라(사람이 적용, 재부팅 창) | — |
| 2 | `[ERD]` 공개 요청 새 상태·전환 단계, `app_database`, `app_sql_audit`, 심사 중 판정·`backup_target` 함수 | 공통 DB | — |
| 3 | 앱 DB 제공 모듈: DB·역할 만들기/지우기, 복제, 쓰기 잠금/해제, S3 백업, 자격 증명 2종(IAM·로컬 비밀번호), Pod Identity 연결, 이미지에 PG16 도구 | 배포 플랫폼 | 2 (운영 반영은 1) |
| 4 | 앱 차트: ServiceAccount 4개, DB 환경 변수, PreSync 마이그레이션 Job, 로컬 Secret, Pod Identity 토큰 확인 | 배포 정의 저장소 | — |
| 5 | `fullstack` 템플릿 DB 모듈(#36 공통 모듈 샘플)과 가드레일 규칙 | 가드레일 | — (4와 병행) |
| 6 | 확인용 배포에 테스트 DB 복제·마이그레이션 연결(DEP-01·MCP `appDatabase` 파라미터, HOOK-01 비동기, DEP-06·09에 DB 단계·실패 사유, 안내 문구) | 배포 플랫폼·포털 | 3, 4, 5 |
| 7 | 공개 승인 비동기 전환(APR-03 202, 상태 기계·중단 복구, 실패 처리, 알림, 승인 상세의 마이그레이션 목록, 앱 상세 표시) | 배포 플랫폼·포털 | 2, 3, 6 |
| 8 | SQL 콘솔: ADB-01·02, SQL-01·03, 포털 앱 상세 「앱 DB」 카드 | 배포 플랫폼·포털 | 2, 3 |
| 9 | 관리자 SQL 콘솔: SQL-02, 운영 관리 서비스 상세 「앱 DB」 | 배포 플랫폼·운영 관리 프론트 | 8 |
| 10 | 폐기 백업·삭제를 앱 DB 단위로(`APP_DB`, 내부 API 「앱 DB 삭제」), !232·#126 조율(나건우 님) | 운영 관리·배포 플랫폼 | 2, 3 (!232 병합 뒤) |
| 11 | 롤백(DEP-13)에 DB 백업 복원 | 배포 플랫폼·포털 | 7 |
| 12 | 로컬 E2E 문서·스킬(비밀번호 경로, PG16 도구) | 문서·도구 | 3, 4 |
| 13 | 데이터 소스 표시 이름 「앱 전용 DB」, ERD 앱 타입 설명, 운영 관리 명세 9.3.5·9.3.9 갱신 | 문서·포털 | 2 |

순서: 1·2·4·5를 함께 시작 → 3 → 6 → 7 → 11. 8·9와 10은 3 뒤에 7과 나란히 합니다. 운영에서 실제로 쓰려면 1을 사람이 먼저 적용해야 합니다.

### 미결 사항

- [ ] 앱 DB 크기 한도(예: 공개 DB 1GiB)와 넘었을 때 처리. 저장공간 자동 확장을 켤지
- [ ] Pod Identity가 `automountServiceAccountToken: false`인 pod에서 동작하는지(차트 작업 4에서 확인)
- [ ] 앱 DB가 없는 앱이 템플릿 DB 모듈을 켜지 않고 뜨는 방법(작업 5)
- [ ] `PROMOTING`·`PROMOTION_FAILED` 이름과 화면 문구 확정(작업 2·7)
