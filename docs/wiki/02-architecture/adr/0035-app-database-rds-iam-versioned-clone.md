# 0035. 앱 전용 DB는 공용 RDS에 앱·버전마다 따로 두고, pod는 RDS IAM 인증으로 접속하며, 공개 승인 때 공개 DB를 복제해 마이그레이션한다

> 2026-10-30: 신규 중단·복구·최종 삭제 정책은 [ADR 0039](0039-stop-backup-restore-delete.md)를 따릅니다. 아래의 기존 Lifecycle·백업 시점 설명은 변경 이력입니다. 공개 승인 시 DB 복제 정책은 유지합니다.

- 상태: 제안
- 날짜: 2026-10-28
- 결정자: 정예준
- 관련: S15P31A406-288, S15P31A406-345(가드레일 정적 검사), S15P31A406-346(확인용 배포 테스트 DB), S15P31A406-337(앱 로그 조회), 공통 모듈 샘플(#36), 공개 배포(#55), 배포 승인(#47), 롤백(#56), 폐기 전 데이터 백업(#126), 운영 데이터 연결 검토(#116), 환경 변수(#115), [ADR 0011](0011-promote-dev-pod-on-approval.md)(일부 수정), [ADR 0014](0014-gitops-deploy-repo-argocd.md), [ADR 0019](0019-mcp-tools-from-rest-api.md), [ADR 0023](0023-platform-ci-gitlab-runner-gitops.md), [ADR 0026](0026-shared-db-schema-source-and-versioned-changes.md), [ADR 0033](0033-two-stage-inactive-cleanup.md), [ADR 0034](0034-app-env-parameter-store-external-secrets.md), [ADR 0036](0036-app-logs-via-ops-internal-api.md)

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

같은 RDS 인스턴스에 플랫폼 DB(`gscode`)와 나란히 **앱 DB를 버전마다 하나씩** 둡니다. 스키마 단위(한 DB에 앱마다 스키마)는 쓰지 않습니다. 앱 DB만 쓰는 RDS를 따로 두지 않고 운영 RDS 하나(`db.t4g.small`, gp3 30GB, 저장공간 자동 확장 없음)를 플랫폼과 나눠 씁니다. 그래서 **DB 하나당 500MB 한도**를 두고, 한도의 합이 앱 몫을 넘으면 새 DB를 만들지 않습니다(사용자 결정 2026-10-28, 아래 [13. 용량 관리](#13-용량-관리)).

| 기준 | DB 단위 | 스키마 단위 |
| --- | --- | --- |
| 복제 | `pg_dump` → 새 DB에 `pg_restore`. 이름을 바꿀 것이 없음 | 같은 DB 안에 복원하려면 스키마 이름을 바꿔야 하는데 `pg_restore`에 그 기능이 없음 |
| 경계 | `CONNECT` 권한이 DB마다 있어 다른 앱·플랫폼 DB에 접속 자체가 안 됨 | 같은 DB에 접속하므로 다른 앱의 스키마·테이블 이름이 카탈로그로 보임 |
| 앱 코드 | 기본 스키마 `public`을 그대로 씀. 설정 없음 | 앱마다 `currentSchema`·Flyway·Hibernate 스키마 설정이 필요 |
| 백업·삭제 | DB 전체 `pg_dump`, `DROP DATABASE … WITH (FORCE)` | 스키마 덤프·`DROP SCHEMA … CASCADE` |
| 비용 | DB마다 카탈로그 약 8MB, 앱마다 동시에 최대 4개(공개·테스트·전환 중 새 복제본·백업 전 이전 DB) | 거의 없음 |
| 크기 한도 | `pg_database_size`로 DB 하나를 그대로 잼 | 스키마 크기는 테이블마다 더해야 하고, 한도를 DB 단위로 걸 수 없음 |

- **이름**: `app_{프로젝트 ID}_{app_database_id}`입니다. 어떤 DB가 어느 환경·release·공개 요청의 것인지는 새 테이블 `app_database`(아래 「스키마 후보」)에 둡니다. 이름에 뜻을 담지 않아 같은 일을 다시 해도 겹치지 않습니다.
- **공개 DB**: 공개 주소의 pod가 쓰는 DB. 공개 승인 때 만들고, 다음 공개 승인이나 롤백 때 백업한 뒤 지웁니다.
- **테스트 DB**: 확인용 pod가 쓰는 DB. 확인용 배포 때마다 새로 만들고(사용자 결정 2026-10-28), 다음 확인용 배포나 공개 승인 뒤에 지웁니다. 백업하지 않습니다.
- **한도**: 공개 DB와 테스트 DB에 각각 500MB입니다. 넘으면 쓰기(`INSERT`·`UPDATE`)를 막고 조회·삭제만 받습니다.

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

- 배포 플랫폼은 마스터 계정 대신 **DB 제공 계정 `gscode_app_provisioner`**(`CREATEDB`, `CREATEROLE`, `pg_signal_backend`)로 DB와 역할을 만들고 지웁니다. PostgreSQL 16에서 `CREATEROLE` 계정은 자기가 만든 역할만 관리할 수 있어 플랫폼 계정(`gscode_app`, 마스터)을 건드릴 수 없습니다. 만든 역할에게 스키마 소유를 넘기려면 그 역할로 `SET ROLE`할 수 있어야 하므로 `ALTER ROLE gscode_app_provisioner SET createrole_self_grant = 'set'`을 둡니다.
- **DB 제공 계정도 비밀번호 없이 IAM 토큰으로 로그인합니다**(2026-10-29 결정, S15P31A406-341). 처음에는 비밀번호를 Parameter Store → External Secrets로 넣으려 했지만, PostgreSQL 16에서는 `CREATEROLE` 계정이라도 **자기가 `ADMIN OPTION`을 가진 역할만** 다른 역할에 줄 수 있습니다. 만든 앱 역할에 `rds_iam`을 주려면(아래 `GRANT rds_iam TO …`) 마스터가 `GRANT rds_iam TO gscode_app_provisioner WITH ADMIN OPTION`을 해야 하고, RDS는 `rds_iam` 구성원을 비밀번호로 로그인시키지 않습니다. 그래서 배포 플랫폼 역할에 `rds-db:connect`(`dbuser:<RDS 리소스 ID>/gscode_app_provisioner`)를 주고 Parameter Store 자리는 두지 않습니다. 로컬 E2E만 비밀번호입니다(9).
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
CREATE ROLE "app-12.prod-rw"    LOGIN CONNECTION LIMIT 3;  -- 문장 시간·임시 파일 제한은 13
CREATE ROLE "app-12.prod-write" NOLOGIN;
GRANT "app-12.prod-write" TO "app-12.prod-rw";
GRANT rds_iam TO "app-12.prod-admin", "app-12.prod-rw";  -- 운영만(DB 제공 계정이 rds_iam의 ADMIN OPTION을 가짐). 로컬은 비밀번호

-- DB마다 (만들기 전에 13의 예약 계산을 통과해야 함)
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

- 이어서 크기 확인 함수(스키마 `gscode_guard`)를 만듭니다(13).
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
    "Resource": "arn:aws:rds-db:us-east-2:<계정>:dbuser:<RDS 리소스 ID>/${aws:PrincipalTag/kubernetes-namespace}.${aws:PrincipalTag/kubernetes-service-account}",
    "Condition": {
      "StringLike": { "aws:PrincipalTag/kubernetes-namespace": "app-*" },
      "StringEquals": {
        "aws:PrincipalTag/kubernetes-service-account": ["prod-rw", "prod-admin", "dev-rw", "dev-admin"],
        "aws:PrincipalTag/eks-cluster-name": "<클러스터>"
      }
    }
  }]
}
```

- 신뢰 정책은 `pods.eks.amazonaws.com`의 `sts:AssumeRole`·`sts:TagSession`만 허용하고, 세션 태그로 이 클러스터(`eks-cluster-arn`)와 ServiceAccount 넷만 받습니다. Namespace `app-*` 조건은 권한 정책에만 둡니다. 신뢰 정책에 짧은 와일드카드를 두면 IAM Access Analyzer가 오류로 봅니다.
- 이름이 맞물리는 방식(S15P31A406-341에서 확인): ServiceAccount `prod-rw`가 Namespace `app-12`에 있으면 세션 태그로 리소스가 `dbuser:<RDS 리소스 ID>/app-12.prod-rw`가 되고, 2의 DB 역할 `"app-12.prod-rw"`와 같습니다. 리소스 ID는 인스턴스 이름이 아니라 `db-…`(Terraform 출력 `rds_resource_id`)이고, 리전은 운영 리전(us-east-2)입니다. 역할 ARN은 Terraform 출력 `app_db_connect_role_arn`입니다.
- 앱 Namespace(`app-{프로젝트 ID}`)마다 ServiceAccount `prod-rw`·`prod-admin`·`dev-rw`·`dev-admin`을 배포 정의 저장소의 **라우팅 차트**(`charts/gscode-routing`)가 만듭니다. 배포 플랫폼은 각 ServiceAccount에 Pod Identity 연결(EKS API `CreatePodIdentityAssociation`)을 만듭니다. 앱 Namespace에 ServiceAccount를 만들 수 있는 것은 Argo CD(배포 정의 저장소)뿐입니다.
  - **왜 라우팅 차트인가**: release 차트(`charts/gscode-app`)가 아니라 라우팅 차트가 만듭니다. release마다 Application이 따로이고, 확인용·공개·전환 중 release가 같은 Namespace에 함께 있습니다. release 차트가 만들면 같은 ServiceAccount를 여러 Application이 소유해 Argo CD가 서로 덮어씁니다. 또 이전 release를 지울 때 ServiceAccount가 prune됩니다. 라우팅 Application은 앱마다 하나이고 앱을 폐기할 때까지 남습니다(S15P31A406-344).
  - **켜는 조건**: `app.yaml`의 `appDatabase: true`일 때만 만듭니다. 앱 DB를 쓰지 않는 앱의 렌더링은 바뀌지 않습니다.
  - **커밋 순서 (배포 플랫폼이 지킴)**: 라우팅과 release Application의 동기화 순서는 보장되지 않습니다. 그래서 앱 DB를 처음 켤 때 다음 순서를 지킵니다.
    1. `app.yaml`의 `appDatabase: true`를 먼저 커밋합니다.
    2. `<앱>-routing` Application이 Synced·Healthy가 될 때까지 기다립니다.
    3. Pod Identity 연결을 만듭니다. 웹훅은 pod를 만들 때만 자격을 넣습니다.
    4. DB를 쓰는 release를 커밋합니다.
  - release 차트는 `database`가 있는데 `appDatabase: true`가 없으면 그리지 않습니다. 그래도 ServiceAccount가 늦게 생기면 Job 컨트롤러가 pod 만들기를 다시 시도합니다. 600초 안에 생기지 않으면 마이그레이션 실패로 끝납니다.
- **배포 플랫폼 역할**에 더하는 권한은 Pod Identity 연결 생성·삭제·조회(클러스터 ARN 조건)와 공용 역할의 `iam:PassRole`(`iam:PassedToService = pods.eks.amazonaws.com`), SQL 콘솔·복제·백업을 위한 `rds-db:connect`(`dbuser:<RDS 리소스 ID>/app-*`, DB 제공 계정 `gscode_app_provisioner`), `cloudwatch:GetMetricStatistics`(13), 이전 공개 DB 백업·롤백 복원용 운영 관리 버킷 `backup/*/db/*` 읽기·쓰기뿐입니다. 역할·정책을 만드는 권한은 주지 않습니다.
  - EKS는 Pod Identity 연결의 Namespace를 IAM 조건 키로 주지 않습니다. 그래서 배포 플랫폼은 연결을 만들 때 **태그 `gscode:purpose=app-db`를 붙여야 하고**(태그 없이 만들면 거절), 이 태그가 있는 연결만 보고 지웁니다. Terraform이 만든 연결(`ManagedBy=terraform`)은 지우거나 태그를 붙일 수 없게 막습니다. 넘길 수 있는 역할이 공용 역할뿐이고, 그 역할은 `app-*` Namespace의 ServiceAccount 넷에서만 권한이 생기므로 다른 Namespace에 연결을 만들어도 쓸모가 없습니다.
- **운영 관리 역할**에는 중단·폐기 백업용으로 `dbuser:<RDS 리소스 ID>/app-*.prod-admin`과 `app-*.dev-admin`만 줍니다. `dev-admin`은 공개 DB가 없는 공개 전 앱의 유일한 테스트 DB를 백업할 때 씁니다([ADR 0039](0039-stop-backup-restore-delete.md)). 토큰은 배포 플랫폼과 같이 Pod Identity 기본 자격 증명으로 서명하고, 덤프 접속에는 감사에서 구분하도록 접속 이름 `gscode-ops-backup`을 붙입니다.
- 앱 pod는 `automountServiceAccountToken: false`입니다([ADR 0034](0034-app-env-parameter-store-external-secrets.md)). 이 설정에서도 **Pod Identity는 동작합니다**(S15P31A406-344 조사).
  - `automountServiceAccountToken`은 쿠버네티스 API 토큰(`kube-api-access-*`)만 막습니다.
  - Pod Identity 웹훅은 audience `pods.eks.amazonaws.com`인 projected 토큰 볼륨 `eks-pod-identity-token`과 `AWS_CONTAINER_CREDENTIALS_FULL_URI`·`AWS_CONTAINER_AUTHORIZATION_TOKEN_FILE`을 따로 넣습니다([EKS 문서](https://docs.aws.amazon.com/eks/latest/userguide/pod-id-how-it-works.html)).
  - 웹훅 소스([amazon-eks-pod-identity-webhook](https://github.com/aws/amazon-eks-pod-identity-webhook) `pkg/handler/handler.go`)는 pod의 Namespace·ServiceAccount에 연결이 있는지만 봅니다. initContainer와 본 컨테이너 모두에 넣고, `automountServiceAccountToken`을 읽지 않습니다.
  - 실제 EKS에서는 첫 앱 DB를 켤 때 pod에 `eks.amazonaws.com/pod-identity: enabled` 라벨과 토큰 볼륨이 붙었는지 확인합니다.
- **이미 맺은 연결은 토큰이 만료돼도 유지**됩니다. 토큰은 새 연결을 맺을 때만 씁니다. IAM 인증은 SSL이 필요하므로 `sslmode=require` 이상입니다.

#### 앱이 받는 값

앱은 **aws-advanced-jdbc-wrapper**(AWS JDBC Wrapper, IAM 플러그인)를 씁니다. 배포 플랫폼이 release `values.yaml`에 DB 이름과 환경만 적고, 앱 차트가 환경 변수로 넣습니다. 비밀값은 없습니다.

배포 정의 저장소의 값 모양은 다음과 같습니다([배포 정의 저장소 MR !10](https://lab.ssafy.com/gscode/gscode-deploy-manifests/-/merge_requests/10)).

| 값 | 파일 | 넣는 곳 |
| --- | --- | --- |
| `appDatabase: true` | `apps/<앱>/app.yaml` | 배포 플랫폼(앱 DB를 처음 켤 때, 위 「커밋 순서」) |
| `database: {name: app_12_58, env: dev}` | `releases/<배포 ID>/values.yaml` | 배포 플랫폼(앱 DB를 쓰는 release. `env`는 `dev`·`prod`) |
| `env.databaseServer: {host, port, iam, region, sizeGuard}` | 루트 Application(`argocd` 차트) | 플랫폼 저장소 `bootstrap.sh`. 운영 `{host: <RDS>, iam: true, region: us-east-2}`, 로컬 `{host: host.docker.internal, iam: false}` |

| 이름 | 확인용 pod 예 | 비고 |
| --- | --- | --- |
| `SPRING_DATASOURCE_URL` | `jdbc:aws-wrapper:postgresql://<RDS>:5432/app_12_58?wrapperPlugins=iam&sslmode=require` | 로컬은 `…/app_12_58?wrapperPlugins=`(빈 값, 플러그인을 모두 끔) |
| `SPRING_DATASOURCE_USERNAME` | `app-12.dev-rw` | ServiceAccount와 같은 이름 |
| `SPRING_DATASOURCE_PASSWORD` | (운영은 넣지 않음) | 로컬 E2E만 |
| `SPRING_FLYWAY_ENABLED` | `false` | 앱 기동 때 마이그레이션하지 않음 |
| `GSCODE_DB_MIGRATE_ONLY` | (마이그레이션 Job만 `true`) | 아래 4 |

- [ADR 0034](0034-app-env-parameter-store-external-secrets.md)가 예약한 `SPRING_`·`GSCODE_` 접두어 안의 이름이라 현업자가 등록한 환경 변수와 겹치지 않습니다. 0034가 미리 막아 둔 `DB_HOST`·`DB_USER`는 **쓰지 않지만 예약은 그대로 둡니다**. 플랫폼이 넣는 이름은 Spring Boot 표준 이름 하나로 정하고, 현업자가 같은 뜻의 다른 이름으로 다른 DB를 가리키는 것을 막기 위해서입니다.
- 드라이버 클래스(`software.amazon.jdbc.Driver`)와 연결 풀 크기는 템플릿 `application.yaml`에 고정합니다.
- 플랫폼 값은 컨테이너 `env`로 넣으므로 현업자 환경 변수(`envFrom`, ADR 0034)보다 우선합니다.
- 로컬에서 `wrapperPlugins`를 생략하지 않고 빈 값으로 두는 이유가 있습니다. 생략하면 기본 플러그인(`failover2`, `efm2`)이 켜지고, 이 플러그인이 감시 연결을 더 열어 제한 계정의 연결 한도(3, [7](#7-연결-수))를 먹습니다.

### 4. 마이그레이션

- **Flyway만** 씁니다. 앱 기동 때 돌리지 않고(`spring.flyway.enabled=false`), Hibernate `ddl-auto`는 템플릿이 `none`으로 고정하며 앱 설정에서 쓰면 정적 검사가 막습니다(14).
- 플랫폼이 **같은 이미지로 「마이그레이션만 하는 Job」**을 **관리 계정**(확인용은 `dev-admin`, 공개는 `prod-admin` ServiceAccount)으로 실행합니다. 앱 차트에 Argo CD **PreSync 훅 Job**으로 두어, Deployment를 바꾸기 전에 끝나게 합니다. 실패하면 동기화가 실패하고 Deployment는 바뀌지 않습니다. 플랫폼이 클러스터에 직접 Job을 만들지 않으므로 [ADR 0014](0014-gitops-deploy-repo-argocd.md)(배포 정의 커밋 → Argo CD)를 그대로 따릅니다.
  - Job은 `GSCODE_DB_MIGRATE_ONLY=true`로 템플릿의 마이그레이션 전용 진입점(웹 서버·스케줄러 없이 DataSource와 Flyway만 띄우고 종료 코드를 남김)을 실행합니다. `backoffLimit: 0`, `activeDeadlineSeconds: 600`입니다.
    - 템플릿 구현(S15P31A406-345): `main`이 이 값을 보면 앱의 빈을 읽지 않는 설정(DataSource·Flyway 자동 구성만)으로 `web-application-type=none` 컨텍스트를 띄우고, 끝나면 0, 실패하면 1로 종료합니다. Flyway는 기록 표와 마이그레이션에 연결을 따로 쓸 수 있어 이 모드만 연결 풀 최대 2입니다(관리 계정 한도 4 안). 지원하는 앱은 `gscode.yaml`에 `capabilities: [app-db-migrate-only]`를 둡니다. 이 처리가 없는 앱은 Job 안에서 웹 서버가 떠 600초 제한으로 실패합니다.
  - **지원 표시(S15P31A406-345·390 공통 계약)**: 앱이 이 진입점을 지원하는지는 저장소 루트 `gscode.yaml`의 최상위 `capabilities` 목록에 `app-db-migrate-only`가 있는지로 정합니다(예: `capabilities: [app-db-migrate-only]`, 여러 줄 목록도 됨). 표준 템플릿(fullstack)이 이 줄을 넣고, 기존 앱 적용 방법에도 이 줄을 포함합니다(345). 표시가 없으면 지원하지 않는 것으로 봅니다. 배포 플랫폼은 앱 DB를 켠 확인용 배포(DEP-01)에서 배포할 커밋의 이 파일을 읽어 표시가 없으면 ERR-ADB-13으로 거절합니다(16절). 지원하지 않는 이미지는 Job에서 웹 서버가 떠 끝나지 않기 때문입니다(운영 2026-10-30).
  - PreSync 훅은 동기화마다 돌지만, 적용할 마이그레이션이 없으면 아무것도 하지 않습니다(환경 변수 변경·실행 정지 때도 같음).
  - Flyway가 끝나면 같은 Job의 다음 단계(플랫폼 이미지)가 모든 테이블에 크기 확인 트리거를 다시 붙입니다(13).
  - 차트 구현([배포 정의 저장소 MR !10](https://lab.ssafy.com/gscode/gscode-deploy-manifests/-/merge_requests/10))은 다음과 같습니다.
    - Job 이름은 `<release>-migrate`이고, 훅 삭제 정책은 `BeforeHookCreation`입니다. 다음 동기화 전까지 Job이 남으므로 실패 로그와 Flyway 컨테이너 시각을 읽을 수 있습니다.
    - `migrate` 컨테이너는 `GSCODE_DB_MIGRATE_ONLY=true`와 `SPRING_FLYWAY_ENABLED=true`를 받습니다.
    - 현업자 환경 변수(`envFrom`)는 넣지 않습니다. 새 버전 Secret은 PreSync 뒤에 생기기 때문입니다. 그래서 마이그레이션 전용 진입점은 현업자 환경 변수 없이 떠야 합니다(작업 5).
    - pod에 `app.kubernetes.io/instance`를 붙이지 않아 Service가 요청을 보내지 않습니다.
  - **크기 확인 단계**는 환경 값 `env.databaseServer.sizeGuard`(`image`, `command`, `args`)로 켭니다. 기본은 비어 있어 Flyway(`migrate`)만 본 컨테이너로 돕니다.
    - 이미지를 넣으면 `migrate`가 initContainer가 되고, 본 컨테이너 `size-guard`가 같은 관리 계정으로 접속합니다.
    - 접속 값은 `PGHOST`·`PGPORT`·`PGDATABASE`·`PGUSER`·`GSCODE_DB_AUTH`(`iam`|`password`)이고, 운영은 `PGSSLMODE=require`·`AWS_REGION`, 로컬은 `PGPASSWORD`를 더 받습니다.
    - 이미지와 명령(S15P31A406-343에서 정함): 이미지는 **배포 플랫폼 이미지**(`gscode/deployment-backend`, PG16 클라이언트 포함)이고, 명령은 Spring을 띄우지 않는 진입점 `SizeGuardMainKt`입니다. 운영 값은 다음과 같습니다(태그는 배포 플랫폼과 같은 것을 씀).

      ```yaml
      sizeGuard:
        image: <ECR>/gscode/deployment-backend:<태그>
        command: ["java", "-cp", "/app/app.jar", "-Dloader.main=kr.co.gscode.deployment.appdb.guard.SizeGuardMainKt",
                  "org.springframework.boot.loader.launch.PropertiesLauncher"]
        args: []
      ```

      - 새 이미지·ECR 저장소를 만들지 않습니다. IAM 토큰은 AWS SDK(Pod Identity 기본 자격 증명)로 만들고, 문장은 JDBC로 한 트랜잭션에서 실행합니다. `aws` CLI·`psql`이 필요 없습니다.
      - 트리거를 하나라도 붙이지 못하면 종료 코드 1로 Job이 실패합니다. 출력에 비밀번호·토큰을 남기지 않습니다.
      - 이미지 확인은 플랫폼 CI(`image-deployment-backend`)가 PG16 도구와 이 진입점을 실행해 봅니다.
      - **태그 따라가기(S15P31A406-387)**: 명령은 `bootstrap.sh`가 루트 Application의 `valuesObject`에 넣고, 이미지는 루트 Application이 값 파일로 읽는 배포 정의 저장소의 `platform/size-guard.yaml`에 둡니다. 플랫폼 저장소 master 파이프라인(`deploy-platform-tags.sh`)이 `platform/values.yaml`의 `deploymentBackend` 태그를 커밋할 때 같은 커밋에서 이 파일을 `<ECR>/gscode/deployment-backend:<그 태그>`로 씁니다. 그래서 릴리스마다 bootstrap을 다시 돌리지 않아도 배포 플랫폼과 같은 태그를 씁니다. 파일이 없으면(`ignoreMissingValueFiles`) 크기 확인 단계 없이 Flyway만 돕니다.
      - 이미지 태그가 바뀌면 루트 Application 값이 바뀌어 앱 DB를 쓰는 release가 모두 다시 동기화되고, PreSync Job이 한 번씩 돕니다. 적용할 마이그레이션이 없으면 Flyway는 아무것도 하지 않고 크기 확인 트리거만 다시 붙입니다(같은 결과).
      - 서비스 노드 역할에 `AmazonEC2ContainerRegistryReadOnly`가 있어 플랫폼 ECR 저장소(`gscode/deployment-backend`)를 그대로 받습니다. 저장소 정책은 없습니다.
- **실패한 마이그레이션은 롤백됩니다.** PostgreSQL은 DDL도 트랜잭션으로 처리합니다. Flyway는 기본값으로 스크립트마다 트랜잭션을 쓰므로 **`spring.flyway.group=true`로 대기 중인 마이그레이션 전체를 한 트랜잭션**으로 묶습니다. 셋 중 둘째가 실패해도 첫째까지 되돌아갑니다. `mixed=false`, `out-of-order=false`, `clean-disabled=true`, `validate-on-migrate=true`입니다.
- **트랜잭션 밖에서 도는 문장은 가드레일 규칙으로 금지**합니다(Jenkins 정적 검사, 14). `CREATE/DROP INDEX CONCURRENTLY`, `REINDEX CONCURRENTLY`, `VACUUM`, `CREATE/DROP DATABASE`, `ALTER SYSTEM`, 트랜잭션 제어(`BEGIN`, `COMMIT`, `ROLLBACK`), 스크립트 설정 `executeInTransaction=false`, Java 마이그레이션입니다. 마이그레이션은 `src/main/resources/db/migration/V*__*.sql`만 둡니다. 복제본은 다른 연결이 없어 `CONCURRENTLY`가 필요 없습니다.
- 확인용 배포가 테스트 DB를 매번 새로 복제하므로, 아직 공개하지 않은 마이그레이션 파일은 고쳐도 체크섬 오류가 나지 않습니다. **이미 공개된 마이그레이션 파일을 고치면** 다음 배포에서 검증이 실패합니다. 가드레일이 로컬 검사에서 미리 알립니다(공개 DB의 `flyway_schema_history`와 비교).

### 5. 복제와 쓰기 잠금

#### 복제

- `CREATE DATABASE … TEMPLATE`은 원본 DB에 다른 연결이 있으면 실패하므로 쓰지 않습니다(공개 pod가 늘 연결돼 있음). **`pg_dump -Fc | pg_restore`**로 복제합니다.
- 배포 플랫폼이 PostgreSQL 16 클라이언트 도구로 직접 실행합니다(운영 관리 이미지와 같은 방식). 원본은 원본 관리 계정, 대상은 대상 관리 계정으로 IAM 토큰을 만들어 접속합니다.
- 옵션은 `pg_dump --no-owner --no-privileges --exclude-schema=gscode_guard`, `pg_restore --no-owner --no-privileges --role=<대상 관리 계정> --exit-on-error --single-transaction`입니다. 복원 뒤 권한(2의 `GRANT`·기본 권한)을 다시 적용합니다.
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
- 마이그레이션 Job이 실패하면 release가 동기화 실패이므로 DEP-06이 실패로 보고, 플랫폼은 Argo CD에서 그 Job의 로그를 읽어 실패 사유에 보여 줍니다. 로그를 읽으려면 Argo CD 플랫폼 계정(`gscode-platform`)에 `logs, get` 권한이 필요합니다(구현은 [16](#16-확인용-배포-연결-작업-6-s15p31a406-346)).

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
- **전환할지는 요청의 「앱 전용 DB」로 정합니다.** 앱 전용 DB를 켠 앱의 공개 요청(DEP-02)에는 요청자가 빠뜨려도 「앱 전용 DB」를 넣습니다. 그래도 빠진 요청(그 전에 만든 요청, 앱 데이터 소스에서 빠진 앱)을 전환 없이 승인하려는데 공개할 release가 테스트 DB를 쓰면 ERR-ADB-14(409)로 거절합니다. 그대로 승격하면 공개 pod가 `dev-rw`로 테스트 DB에 붙고, 앱 차트가 공개 release에만 받는 공용 데이터·Athena 설정을 거부해 Argo CD가 동기화하지 못하기 때문입니다(2026-11-04 앱 29, S15P31A406-511).
- 1단계(쓰기 잠금) 전에 새 공개 DB 몫을 예약합니다(13의 2차 차단). 공간이 모자라면 공개 DB를 잠그지 않고 전환 실패로 끝냅니다. 확인용 배포도 테스트 DB를 만들기 전에 같은 예약을 합니다.
- **같은 이미지로 pod를 다시 시작하는 이유**: 심사한 pod는 테스트 DB에 붙어 있었습니다. 다시 시작해 (1) 접속 계정을 확인용(`dev-rw`)에서 공개(`prod-rw`)로 바꾸고 (2) 테스트 데이터로 채운 앱 안의 캐시·세션을 비웁니다. 이미지는 그대로라 심사한 코드가 공개됩니다. 재시작하는 동안 공개 주소는 이전 버전 pod가 **읽기 전용으로** 응답하고, 확인용 주소는 롤링 재시작이라 테스트 DB에 붙은 pod와 새 pod가 잠깐 섞여 응답합니다.
- 전환 뒤 확인용 주소도 승격한 release를 가리키므로([ADR 0014](0014-gitops-deploy-repo-argocd.md)) 확인용 주소에서는 공개 데이터가 보입니다.
- 이전 공개 DB의 백업은 [ADR 0033](0033-two-stage-inactive-cleanup.md)과 같은 S3 운영 관리 버킷 `backup/{프로젝트 ID}/db/{DB 이름}.dump`에 두고 `pg_restore --list`로 검증한 뒤 지웁니다. 버킷 수명 주기가 만든 날 + 90일에 지웁니다. 백업이 실패하면 DB를 지우지 않고 다음 정리 배치가 다시 시도합니다(공개에는 영향 없음).
- **중단 복구**: 단계는 `publish_request`에 기록합니다. 플랫폼이 다시 뜨면 주소 전환(5) 전이면 실패 처리 쪽으로, 뒤면 해제·정리 쪽으로 이어 갑니다.

#### 실패 처리

복제(2), 마이그레이션(3), 재시작 뒤 Healthy(4) 중 하나가 실패하거나 제한 시간을 넘으면 다음을 합니다.

1. release 커밋을 되돌립니다(커밋했으면). 심사한 pod는 테스트 DB·`dev-rw`로 돌아가거나 아예 바뀌지 않습니다.
2. 새 복제본을 지웁니다.
3. 쓰기 잠금을 풉니다. **공개 pod와 공개 DB, 확인용 pod와 테스트 DB는 모두 그대로**입니다. 테스트 DB를 덮어쓰지 않고 별도 복제본에 마이그레이션했기 때문입니다.
4. 공개 요청을 `PROMOTION_FAILED`로 끝내고 실패 단계와 오류(마이그레이션 로그 끝 100줄, 비밀값 가림)를 남깁니다.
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
- 구현은 [18](#18-롤백-작업-11-s15p31a406-35156)에 있습니다.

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

- **템플릿 연결 풀**: `maximum-pool-size: 1`, `minimum-idle: 1`, `connection-timeout: 5s`. 고정 풀이라 `idle-timeout`은 두지 않습니다(S15P31A406-508). pod마다 연결 하나이고, 한 pod 안의 DB 작업은 줄을 섭니다. 트래픽이 적은 사내 앱을 기준으로 합니다.
- (2026-11-03) 공개 제한 계정 `prod-rw`는 공용 데이터 DB 연결까지 쓰므로 한도를 **5**로 올렸습니다([ADR 0041](0041-shared-data-database.md) 5절). 아래 3은 `dev-rw`와 그 전의 `prod-rw` 값입니다.
- **역할별 `CONNECTION LIMIT`**: 제한 계정 `prod-rw`·`dev-rw` 각 **3**(이후 공용 데이터·개발용 샘플 DB 연결로 둘 다 **5**, [ADR 0041](0041-shared-data-database.md)·[0056](0056-dev-sample-datasets.md). 사용자 결정 2026-10-28, pod 1 + 롤링 재시작 중 새 pod 1 + 담당자 SQL 콘솔 1), `prod-admin`·`dev-admin` 각 4(마이그레이션 2 + 콘솔 1 + 덤프 1). 한도 3에 풀 3을 두면 재시작 때 새 pod가 연결을 얻지 못해 기동에 실패할 수 있어(Hikari는 시작 때 연결에 실패하면 종료) 풀을 1로 줄입니다. 관리자가 복제 수를 올리면(OPS-08) 플랫폼이 제한 계정 한도를 `2 × 복제 수 + 1`로 함께 올립니다.
- 앱마다 평소 2개(공개·확인용 pod 각 1), 제한 계정으로 최대 6개입니다. 관리 계정은 마이그레이션·관리자 콘솔·복제 때만 잠깐 씁니다. 앱 DB는 최대 40개(13)라 앱 DB를 쓰는 앱은 평소 약 20개이므로, 모두 바빠도 제한 계정 약 120개로 135개 안에 들어옵니다. CloudWatch `DatabaseConnections`가 150(80%)을 넘으면 관리자에게 알립니다. 부족해지면 인스턴스를 `db.t4g.medium`(약 400)으로 올리는 것을 먼저 검토합니다(RDS Proxy는 비용이 더 큼).

### 8. 감사

- **플랫폼 SQL 콘솔**: 실행한 사람·시각·앱·환경·DB·계정 종류·문장 원문·읽기/쓰기·처리 행 수·소요 시간·결과(SQLSTATE)·IP를 플랫폼 DB(`app_sql_audit`, 가칭)에 남깁니다. 1년 보관하고 수정·삭제 API를 두지 않습니다(#120 감사 로그와 같은 기준).
- **pgaudit**: 전용 RDS 파라미터 그룹 `gscode-postgres16`에 `shared_preload_libraries = pg_stat_statements,pg_tle,pgaudit`(기본값 둘에 더함), `pgaudit.role = rds_pgaudit`, `pgaudit.log = none`(전체), `pgaudit.log_parameter = off`(값의 개인정보를 로그에 남기지 않음)를 둡니다. 역할별로 관리 계정은 `ddl, write, role`, 제한 계정은 `ddl, role`입니다. 앱 pod의 일상 DML은 양이 많아 남기지 않고, 권한 오류는 PostgreSQL 기본 오류 로그로 남습니다.
- `pgaudit.log`도 superuser 전용 설정이라, DB 제공 계정이 역할에 걸려면 `temp_file_limit`처럼 `GRANT SET ON PARAMETER pgaudit.log`가 필요합니다(13).
- RDS의 `postgresql` 로그(pgaudit 감사, 오류)는 **CloudWatch Logs로 내보내지 않습니다**(사용자 결정 2026-10-29). RDS가 인스턴스에 사흘(`rds.log_retention_period` 기본값) 보관하므로, 조사할 때는 콘솔(RDS → 로그 및 이벤트)이나 `rds:DownloadDBLogFilePortion`으로 봅니다. 감사 로그를 1년 보관해야 하면(#120) 그때 수집 방법을 다시 정합니다.

### 9. 로컬 E2E

로컬(Docker Desktop Kubernetes, 루트 compose PostgreSQL)에는 IAM이 없습니다.

- 배포 플랫폼은 접속 자격을 `AppDbCredentials` 인터페이스로 다룹니다. 운영은 `IamAppDbCredentials`(RDS 토큰), 로컬은 `PasswordAppDbCredentials`입니다. 로컬 비밀번호는 로컬 전용 키로 역할 이름의 HMAC을 만들어 쓰므로 저장할 곳이 없습니다(`APP_DB_LOCAL_PASSWORD_KEY`).
- 로컬은 역할을 `WITH PASSWORD`로 만들고 `rds_iam`을 주지 않습니다. 앱 Namespace에 Secret `app-db-<env>`를 kubectl로 씁니다(ADR 0034의 `KubectlAppEnvStore`와 같은 방식). 키는 `rw-password`(제한 계정)·`admin-password`(관리 계정)입니다. 앱 차트는 pod에 `rw-password`를, 마이그레이션 Job에 `admin-password`를 `SPRING_DATASOURCE_PASSWORD`로 넣습니다(크기 확인 단계는 `PGPASSWORD`). Secret이 없으면 컨테이너가 뜨지 않고 기다립니다. URL은 `wrapperPlugins=`(빈 값)로 `host.docker.internal`을 가리킵니다. Pod Identity 연결은 만들지 않습니다.
- 로컬에서 배포 백엔드를 띄우는 PC에 PostgreSQL 16 클라이언트 도구(`pg_dump`, `pg_restore`)가 있어야 합니다. [로컬 통합 테스트](../../03-conventions/local-e2e.md)에 적습니다.
- 로컬 준비(S15P31A406-352): `infra/k8s/local/app-db-setup.sh`가 루트 compose PostgreSQL에 DB 제공 계정(비밀번호 로그인, `rds_iam` 없음)을 만들고 PUBLIC `CONNECT`를 회수하며, SeaweedFS 백업 버킷과 `.env`의 `APP_DB_*` 키를 채우고 `APP_DB_ENABLED=true`로 바꿉니다. 로컬 `bootstrap.sh`는 루트 Application에 `env.databaseServer: {host: host.docker.internal, port: <POSTGRES_PORT, 기본 15432>, iam: false}`를 넣습니다. compose는 PostgreSQL을 호스트 15432로 열므로 차트 기본 포트(5432)가 아니라 이 포트를 넣어야 합니다. 절차는 [로컬 통합 테스트 「앱 전용 DB」](../../03-conventions/local-e2e.md#앱-전용-db-s15p31a406-343)에 있습니다.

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

#### API

| ID | 이름 | 메서드·경로 | 권한 | MCP |
| --- | --- | --- | --- | --- |
| ADB-01 | 앱 DB 상태 | `GET /api/v1/projects/{projectId}/database` | 소유자, 관리자 | `get_app_database`(`@McpApi`) |
| ADB-02 | 앱 DB 테이블·컬럼 목록 | `GET /api/v1/projects/{projectId}/database/{env}/tables` | 소유자, 관리자 | `get_app_database_tables`(`@McpApi`) |
| SQL-01 | SQL 실행(담당자, 제한 계정) | `POST /api/v1/projects/{projectId}/database/{env}/query` | 소유자 | `@McpExcluded` |
| SQL-02 | SQL 실행(관리자, 관리 계정) | `POST /api/v1/admin/projects/{projectId}/database/{env}/query` | 관리자 | `@McpExcluded`(관리자 API) |
| SQL-03 | SQL 실행 기록 | `GET /api/v1/projects/{projectId}/database/query-logs?env={}&page={}&size={}` | 소유자, 관리자 | `@McpExcluded` |
| ADB-03 | 앱 DB 공간 정리(관리자, 테이블 하나 `VACUUM FULL`) | `POST /api/v1/admin/projects/{projectId}/database/{env}/vacuum` | 관리자 | `@McpExcluded`(관리자 API) |

- `env`는 `dev`(테스트 DB) 또는 `prod`(공개 DB)입니다. ADB-01은 환경별 DB 유무·크기·Flyway 적용 버전·전환 중 여부를 주고, DB 이름·호스트는 주지 않습니다.
- **SQL 실행은 MCP로 열지 않습니다(조회만도 열지 않음).** 테스트 DB도 공개 데이터의 사본이라 결과에 개인정보가 들어갈 수 있고, 결과가 AI 대화(외부 모델)로 나가면 되돌릴 수 없습니다. 데이터 안의 문자열이 AI에게 지시처럼 읽힐 수도 있습니다. AI가 코드를 쓰는 데 필요한 것은 스키마이므로 테이블·컬럼 이름과 타입(ADB-02)만 엽니다. SQL-03도 문장 원문에 값이 들어갈 수 있어 닫습니다.
- **구현(S15P31A406-348, 작업 8)**: ADB-01·02, SQL-01·03을 배포 플랫폼 `kr.co.gscode.deployment.appdb.console`에 두고 [API 명세](../api-spec.md#앱-dbsql-콘솔-구현-계약-adb-0102-sql-0103-s15p31a406-348)에 더했습니다. 정한 것은 다음과 같습니다.
  - 연결은 `AppDatabaseService.connect`(그 환경 계정으로 직접 로그인)로 엽니다. ADB-02의 카탈로그와 ADB-01의 Flyway 버전도 제한 계정으로 읽습니다.
  - 실행 전에 거절하는 첫 낱말은 위 목록에 `START`·`END`·`ABORT`·`RELEASE`·`PREPARE`·`DISCARD`·`UNLISTEN`을 더했습니다. 여러 문장은 JDBC 드라이버가 `;`로 나눠 보내므로 서버에만 맡기지 않고 플랫폼이 문자열·인용·주석 밖의 `;`를 보고 거절합니다. 문장 길이는 20,000자까지입니다.
  - 오류 코드: ERR-ADB-03(공개 DB 쓰기 확인 필요), 04(실행할 수 없는 문장), 05(DB가 거절, 메시지 첫 줄·SQLSTATE), 06(쓸 수 있는 앱 DB 없음), 07(동시 실행·연결 한도), 08(전환 중 공개 DB 쓰기).
  - 확인이 필요했던 실행도 감사에 남깁니다(`is_write` true, `25006`). 요청 IP는 믿는 앞단 프록시(운영 ALB·Envoy 2단)가 `X-Forwarded-For` 끝에 붙인 사용자 주소입니다. 요청자가 보낼 수 있는 첫 값은 쓰지 않습니다(S15P31A406-556).
- **구현(S15P31A406-349, 작업 9)**: SQL-02와 ADB-03을 같은 패키지의 `AdminAppDbConsoleController`(`/api/v1/admin/projects/{projectId}/database`)에 두고 [API 명세](../api-spec.md#관리자-sql-콘솔공간-정리-구현-계약-sql-02-adb-03-s15p31a406-349)에 더했습니다. 정한 것은 다음과 같습니다.
  - 운영 관리 화면이 같은 출처로 부르도록 상태·스키마·실행 기록(ADB-01·02, SQL-03)도 같은 응답으로 관리자 경로 아래에 둡니다. 관리자 경로는 모두 관리자만이고, 관리 계정으로 접속합니다(상태의 Flyway 버전·카탈로그 포함). 실행 기록은 두 콘솔의 기록을 함께 보여 주고 `account`로 나눕니다.
  - 관리자 콘솔도 공개 DB는 `READ ONLY`로 먼저 실행해 쓰기·DDL이면 확인을 받고, 공개 승인 전환 중에는 조회만 합니다. 안전장치(한 문장, 거절 낱말, 결과 한도, 동시 실행 하나)는 담당자 콘솔과 같고 문장 시간만 60초입니다.
  - Envoy Gateway의 기본 요청 시간 제한이 15초라 운영 관리 주소의 `/api/v1/admin/projects` 규칙만 75초로 늘렸습니다. 입구 ALB의 유휴 시간 제한(기본 60초)은 그대로이므로 60초 가까이 걸린 문장은 응답 전에 끊길 수 있습니다(DB는 문장 시간 제한으로 멈추고 감사는 남음).
  - 새 오류 코드는 없습니다. 공간 정리에 없는 테이블을 주면 ERR-COMMON-01(`table`)입니다.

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

### 13. 용량 관리

RDS는 운영 RDS 하나(`gscode`, `db.t4g.small`, gp3 30GB, 저장공간 자동 확장 없음)만 씁니다. 앱 DB만 쓰는 RDS로 나누지 않습니다(사용자 결정 2026-10-28). 플랫폼과 앱 DB가 디스크 하나를 같이 쓰므로, 앱이 공간을 채워 플랫폼(로그인·배포·운영 관리)까지 멈추는 일을 막는 것이 목표입니다. 그래서 **DB마다 한도를 두고 쓰기마다 확인하며, 한도의 합이 앱 몫을 넘으면 새 DB를 만들지 않습니다.**

#### 공간 나누기

| 몫 | 크기 | 근거 |
| --- | --- | --- |
| 플랫폼 예약 | 10GB | 지금 플랫폼 사용 약 1.2GB(플랫폼 DB, 시스템 카탈로그, WAL). 체크포인트 사이에 쌓이는 WAL과 VACUUM이 쓰는 임시 공간, 감사 기록(1년 보관)·배포 이력이 느는 몫, 앱 쓰기가 한도를 잠깐 넘는 몫(아래 「남는 위험」)을 함께 받습니다 |
| 앱 몫 | 20GB | DB 하나당 한도 500MB × 최대 40개 |

- 앱 DB는 앱마다 평소 2개(공개·테스트), 전환 중에는 잠깐 3~4개입니다. 40개면 평소 약 20개 앱이 앱 DB를 쓸 수 있습니다. 모자라면 사람이 판단해 할당 저장공간을 늘리고 앱 몫을 다시 정합니다.

#### DB 한도 500MB: 쓰기마다 확인

- 한도는 공개 DB와 테스트 DB에 **각각** 500MB(`524288000` 바이트)이고, `pg_database_size`(테이블·인덱스·TOAST·빈 공간·카탈로그 약 8MB 포함)로 잽니다.
- DB를 만들 때 DB 제공 계정이 그 DB에 스키마 `gscode_guard`와 확인 함수를 만듭니다. 둘 다 DB 제공 계정 소유라 앱의 관리 계정도 바꿀 수 없습니다. 한도는 함수 안에 숫자로 둡니다. 세션 설정(GUC)으로 두면 앱이 `SET`으로 바꿀 수 있기 때문입니다.

```sql
-- DB 제공 계정, 새 앱 DB에 접속해서
CREATE SCHEMA gscode_guard;
REVOKE ALL ON SCHEMA gscode_guard FROM PUBLIC;
GRANT USAGE ON SCHEMA gscode_guard TO "app-12.prod-admin";
CREATE FUNCTION gscode_guard.check_size() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF pg_database_size(current_database()) > 524288000 THEN
    RAISE EXCEPTION 'app database size limit exceeded (500MB)' USING ERRCODE = 'GS001';
  END IF;
  RETURN NULL;
END $$;
REVOKE ALL ON FUNCTION gscode_guard.check_size() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION gscode_guard.check_size() TO "app-12.prod-admin";  -- 트리거를 붙일 때만 확인함
```

- **트리거**: 마이그레이션 Job이 Flyway 뒤에 스키마 `public`의 **모든 테이블**(파티션, `flyway_schema_history` 포함)에 문장 단위 트리거를 다시 붙입니다. 마이그레이션이 테이블을 새로 만들거나 트리거를 지워도 이 단계에서 다시 붙습니다.

```sql
CREATE OR REPLACE TRIGGER gscode_size_guard
  AFTER INSERT OR UPDATE ON public.<테이블>
  FOR EACH STATEMENT EXECUTE FUNCTION gscode_guard.check_size();
```

- 트리거를 붙이는 일은 **앱 이미지가 아니라 플랫폼 이미지**가 합니다. 마이그레이션 Job은 initContainer에서 앱 이미지로 Flyway를 돌리고, 끝나면 본 컨테이너에서 플랫폼의 PG16 클라이언트 이미지가 같은 관리 계정(IAM 토큰)으로 위 문장을 실행합니다. 제작자가 템플릿의 마이그레이션 진입점을 고쳐도 빠지지 않습니다. 트리거를 붙이지 못하면 Job이 실패하므로 마이그레이션 실패와 같게 처리합니다.
- **한도를 넘으면** 그 문장이 오류(SQLSTATE `GS001`)를 내고 트랜잭션이 롤백됩니다. `SELECT`와 `DELETE`는 트리거가 없어 그대로 됩니다. 문장 단위(`FOR EACH STATEMENT`)라 대량 입력도 문장마다 한 번만 잽니다. `AFTER`라서 그 문장이 쓴 양까지 보고 판단합니다. `COPY FROM`·`INSERT … ON CONFLICT`·`MERGE`도 같은 트리거가 돕니다.
- 템플릿의 공통 오류 처리는 `GS001`을 「저장 공간이 가득 찼습니다. 앱 담당자에게 문의해 주세요」로 바꿔 보여 줍니다(쓰기 잠금 `42501`과 같은 방식).
- **복제**: `pg_dump --exclude-schema=gscode_guard`로 확인 함수는 옮기지 않습니다. 대상 DB를 만들 때 함수를 먼저 만들어 두므로, 덤프에 든 트리거 정의가 그대로 복원됩니다. 원본 DB가 이미 한도를 넘었으면 복제본도 쓰기가 막힙니다.
- 관리자 SQL 콘솔의 DDL로 만든 테이블은 다음 마이그레이션 Job 때 트리거가 붙습니다. 그 사이에는 1분 측정이 잡습니다.

#### 앱 계정 제한

| 설정 | 제한 계정(`prod-rw`·`dev-rw`, 앱 pod) | 관리 계정(`prod-admin`·`dev-admin`, 마이그레이션·관리자 콘솔) | 이유 |
| --- | --- | --- | --- |
| `statement_timeout` | 30초 | 두지 않음(마이그레이션 Job 600초, 관리자 콘솔 60초가 막음) | 무거운 문장이 플랫폼과 같이 쓰는 CPU·IO를 오래 잡지 않게 하고, 문장 하나가 한도를 넘는 양을 줄임 |
| `CONNECTION LIMIT` | 3 | 4(지금 그대로) | 연결 수(7) |
| `temp_file_limit` | 256MB | 512MB | 정렬·해시가 넘친 임시 파일도 같은 디스크에 생기고 `pg_database_size`에 잡히지 않음. 관리 계정은 마이그레이션의 인덱스 만들기를 위해 조금 크게 |

```sql
ALTER ROLE "app-12.prod-rw" SET statement_timeout = '30s';
ALTER ROLE "app-12.prod-rw" SET temp_file_limit = '256MB';
ALTER ROLE "app-12.prod-admin" SET temp_file_limit = '512MB';
```

- `temp_file_limit`은 superuser 전용 설정이라 앱이 세션에서 바꿀 수 없습니다. 대신 DB 제공 계정이 역할에 걸 수 있도록 마스터 계정이 한 번 `GRANT SET ON PARAMETER temp_file_limit TO gscode_app_provisioner`를 실행해야 합니다(PostgreSQL 15부터). RDS에서 안 되면 파라미터 그룹 전체 값(1GB)으로 둡니다(작업 1에서 확인).
- `statement_timeout`은 앱이 세션에서 `SET`으로 바꿀 수 있습니다. 가드레일 규칙으로 코드·설정에서 바꾸지 못하게 합니다.

#### 1분 측정과 경보

- 배포 플랫폼이 1분마다 DB 제공 계정으로 `SELECT datname, pg_database_size(datname) FROM pg_database WHERE datname LIKE 'app\_%'`를 한 번 실행하고, `app_database`에 크기와 잰 시각을 남깁니다. ADB-01과 승인 상세의 공개 DB 크기는 이 값을 씁니다.
- 400MB(80%)를 넘으면 앱 담당자에게, 500MB를 넘으면 담당자와 관리자에게 알립니다(플랫폼 알림 + Teams·Outlook, 같은 DB에 하루 한 번).
- 측정은 트리거가 막지 못하는 쓰기도 잡습니다. 대용량 객체(`lo_*`), 관리 계정의 임시 테이블·인덱스, 트리거를 붙이기 전의 테이블, 앱이 바꾼 `statement_timeout`입니다.
- **CloudWatch `FreeStorageSpace` 경보**: 10GB 아래(주의, 새 앱 DB도 이 기준에서 멈춤)와 5GB 아래(위험) 둘을 연결 수 경보와 같은 경로로 관리자에게 보냅니다. 경로는 SNS 주제 `gscode-ops-alerts`의 이메일 구독입니다(받는 주소는 `terraform.tfvars`의 `alarm_emails`). 운영 계정에 다른 알림 경로(경보·SNS·Teams 연동)가 없어, 추가 요금 없는 SNS 이메일을 골랐습니다. RDS 기본 지표와 경보 10개, SNS 이메일 월 1,000건까지는 무료입니다.

#### 새 DB를 만들 수 있는지: 한도로 예약해서 셈

실제 크기가 아니라 **DB마다 한도(500MB)를 예약한 것으로** 셉니다. 실제 크기로 세면 작은 DB를 많이 만든 뒤 한꺼번에 자랄 때 막을 수 없기 때문입니다. 다음 두 조건을 모두 만족할 때만 새 앱 DB를 만듭니다.

1. **예약**: `(지금 있는 앱 DB 수 + 새로 만들 수) × 500MB ≤ 앱 몫 20GB`. 그래서 앱 DB는 최대 40개입니다. 「지금 있는 앱 DB」는 `app_database`에서 지우지 않은 행 전부입니다(공개·테스트·전환 중 복제본·백업을 기다리는 이전 공개 DB·만드는 중인 DB).
2. **실제 남은 공간**: `FreeStorageSpace − 새로 만들 수 × 500MB ≥ 플랫폼 예약 10GB`. 계산과 실제가 어긋날 때(플랫폼 DB가 예상보다 커짐, 지우지 못한 DB·WAL·임시 파일이 쌓임)를 잡습니다. 앱 DB가 실제로 많이 차 있으면 40개 전에 멈출 수 있습니다(안전한 쪽). `FreeStorageSpace`는 CloudWatch에서 최근 5분 최솟값을 읽습니다(`cloudwatch:GetMetricStatistics`, 배포 플랫폼 역할에 더함, 무료 API 요청 범위 안). 읽지 못하면 만들지 않습니다.

| 작업 | 새로 만들 수 | 이유 |
| --- | --- | --- |
| 확인용 배포(앱 DB 켜짐) | 1 | 새 테스트 DB. 이전 테스트 DB는 새 pod가 뜬 뒤 지우므로 잠깐 함께 있음(지금 있는 수에 이미 셈) |
| 공개 요청·공개 승인 전환 | 1 | 새 공개 DB(복제본). 이전 공개 DB는 전환·백업이 끝날 때까지 함께 있음. 첫 공개도 1 |
| 롤백(DEP-13) | 1 | 백업을 복원할 DB |

#### 이중 차단

**1차: 요청 단계.** 잠금 없이 위 두 조건을 계산해, 모자라면 Jenkins 실행·요청 저장·승인 전에 **ERR-ADB-01로 바로 거절**합니다. 사용자는 빌드를 기다리지 않고 바로 압니다.

- 확인용 배포 요청(DEP-01, MCP `request_dev_deploy`): `appDatabase: true`를 보냈거나 이미 앱 DB가 켜진 앱.
- 공개 요청(DEP-02, MCP `request_release_deploy`): 「앱 전용 DB」 데이터 소스가 든 요청.
- 승인(APR-03): 승인을 기록하기 전에 다시 확인합니다. 모자라면 요청은 `PENDING` 그대로이고, 공간을 확보한 뒤 승인자가 다시 승인합니다.
- 롤백(DEP-13).

**2차: DB 제공 모듈.** 요청과 실제 만들기 사이(빌드 시간 등)에 다른 앱이 공간을 가져갈 수 있으므로, `CREATE DATABASE`·복제 **직전에** 다시 확인합니다. 이것이 실제 기준입니다.

1. 플랫폼 DB에서 앱 DB 예약용 advisory lock(`pg_advisory_xact_lock`)을 잡고 두 조건을 다시 계산합니다.
2. 통과하면 같은 트랜잭션에서 `app_database`에 `CREATING` 행을 넣고 커밋합니다. 이 행이 예약이라, 배포 플랫폼 pod 여럿이 동시에 만들어도 합이 앱 몫을 넘지 않습니다.
3. 그 뒤에 `CREATE DATABASE`(트랜잭션 안에서 실행할 수 없음)와 복제를 합니다. 실패해 지우면 행을 지운 상태로 바꿔 예약을 돌려줍니다.

모자라면 DB를 만들지 않고 실패로 남깁니다.

- 확인용 배포: `develop_deploy_status`를 `FAILED`로, 실패 사유(DEP-09 플랫폼 쪽 실패)에 ERR-ADB-01 문구를 남깁니다. 지금 확인용 pod와 테스트 DB는 그대로입니다.
- 공개 승인 전환: 예약은 **쓰기 잠금(1단계) 전에** 합니다. 모자라면 공개 DB를 잠그지 않고 `PROMOTION_FAILED`(단계 「앱 DB 공간 확보」)로 끝내고 요청자·승인자에게 알립니다.
- 롤백: 실패로 끝내고 지금 공개 버전을 그대로 둡니다.

#### 오류 코드와 알림

| 코드 | HTTP | 메시지 | 설명 |
| --- | --- | --- | --- |
| ERR-ADB-01 | 409 | 앱 DB 공간이 부족합니다. 관리자에게 문의해 주세요. | 플랫폼 RDS의 앱 몫(20GB, DB마다 500MB 예약)이 찼거나, 실제 남은 공간이 플랫폼 예약(10GB)보다 적어 새 앱 DB를 만들 수 없습니다. DEP-01·02·13, APR-03과 확인용 배포·전환 실패 사유에 씁니다. |
| ERR-ADB-02 | 409 | 앱 DB가 한도(500MB)를 넘어 저장할 수 없습니다. 데이터를 지운 뒤 관리자에게 공간 정리를 요청해 주세요. | SQL 콘솔(SQL-01·02)의 쓰기 문장이 크기 확인 트리거(`GS001`)에 막혔습니다. 조회·삭제는 됩니다. |

- ERR-ADB-01이 나면(1차·2차 모두) 관리자에게 플랫폼 알림과 Teams·Outlook을 보냅니다. 제목 `앱 DB 공간 부족`, 내용은 앱·작업·지금 앱 DB 수/40·`FreeStorageSpace`입니다. 같은 원인은 1시간에 한 번만 보냅니다.
- 앱 DB 예약이 앱 몫의 80%(32개)를 넘으면 관리자에게 미리 알립니다(하루 한 번).
- API 명세의 오류 코드 표에는 구현 MR(작업 3·6)에서 더합니다.

#### 한도를 넘었을 때 공간 되찾기

- `DELETE`와 autovacuum은 파일 안의 빈 공간을 다시 쓰게 할 뿐 **파일을 줄이지 않으므로**, 지워도 `pg_database_size`는 거의 줄지 않고 쓰기가 계속 막힙니다. 롤백된 문장이 늘린 파일도 그대로 남습니다.
- 관리자가 운영 관리 서비스 상세 「앱 DB」에서 **「공간 정리」**를 실행합니다. 배포 플랫폼이 관리 계정으로 테이블마다 `VACUUM FULL`을 돌립니다(트랜잭션 밖이라 SQL 콘솔로는 할 수 없음). 테이블마다 잠깐 전체 잠금이 걸리지만 500MB 이하라 수십 초 안팎입니다. 담당자는 데이터를 지운 뒤 관리자에게 요청합니다(ERR-ADB-02·앱 오류 문구에 안내).
  - 구현(S15P31A406-349): API(ADB-03)는 요청 하나가 Gateway·ALB 시간 제한을 넘지 않도록 **테이블 하나씩** 받고, 화면이 테이블(뷰 제외)마다 차례로 부릅니다. 문장 60초·잠금 3초라 앱이 잡고 있는 테이블은 실패로 건너뛰고 끝에 알립니다. 끝나면 `app_database`의 크기를 바로 바꾸고, 공개 승인 전환 중에는 공개 DB를 정리하지 않습니다. 실행은 `app_sql_audit`(`ADMIN`, `VACUUM FULL public."<테이블>"`)에 남깁니다.
- 테스트 DB는 다음 확인용 배포의 새 복제가, 공개 DB는 다음 공개 승인의 복제가 지운 공간을 빼고 새로 만들므로 저절로 줄어듭니다.

#### 저장공간 자동 확장을 켜지 않는 이유

- RDS 저장공간 자동 확장(`max_allocated_storage`)은 공간이 모자라면 할당을 저절로 늘립니다. 앱 버그(끝없이 도는 `INSERT` 등)나 쌓인 WAL·복제본 때문에도 늘어납니다.
- **한 번 늘린 RDS 저장공간은 줄일 수 없습니다.** 줄이려면 새 인스턴스를 만들어 옮겨야 합니다. 버그 하나로 비용이 조용히 늘고 되돌릴 수 없습니다.
- 그래서 한도와 예약으로 30GB 안에 머물게 하고, 늘려야 하면 경보를 본 사람이 판단해 늘립니다.

#### 남는 위험

- **문장 하나만큼은 한도를 넘을 수 있습니다.** 트리거는 문장이 끝난 뒤 재므로, 문장 하나(제한 계정 최대 30초)가 쓴 양만큼 넘었다가 롤백됩니다. 롤백돼도 늘어난 파일은 공간 정리 전까지 남습니다. 이론상 30초 동안 gp3 기본 처리량(125MB/s)만큼 쓸 수 있지만, `db.t4g.small`의 CPU가 먼저 막혀 실제로는 훨씬 적습니다. 플랫폼 예약 10GB가 이 몫도 받습니다.
- **플랫폼과 디스크·CPU·IO·연결을 같이 쓰는 구조는 그대로입니다.** 한 앱의 무거운 문장이 플랫폼을 느리게 할 수 있습니다. 문장 시간·연결 수·임시 파일 제한이 그 크기를 줄일 뿐 없애지는 못합니다.
- 앱이 세션에서 `statement_timeout`을 바꾸거나, 트리거가 보지 않는 쓰기(대용량 객체 등)를 하면 한도를 더 넘을 수 있습니다. 가드레일 규칙과 1분 측정·알림으로 잡습니다.
- **검토한 대안: 앱 전용 RDS.** `db.t4g.micro` 단일 AZ + gp3 20GB를 따로 두면 디스크·CPU·연결이 플랫폼과 완전히 나뉩니다. 월 약 14 USD가 더 들어 채택하지 않았습니다(사용자 결정 2026-10-28). 위 위험이 실제로 문제가 되면 다시 검토합니다.

### 14. 마이그레이션·쿼리 검사

마이그레이션과 쿼리를 세 곳에서 나눠 봅니다(사용자 결정 2026-10-28). **Jenkins는 파일만 읽고, DB에 실제로 실행하는 검증은 확인용 배포의 마이그레이션 Job에서만, 실행 중인 쿼리는 느린 쿼리 기록으로** 봅니다.

| 단계 | 하는 일 | 하지 않는 일 |
| --- | --- | --- |
| Jenkins(확인용 배포 빌드) | Flyway SQL·앱 설정 정적 검사(가드레일 규칙) | DB 실행(빈 PostgreSQL 컨테이너에 적용, `EXPLAIN ANALYZE`) |
| 확인용 배포 마이그레이션 Job | 테스트 DB 복제본에 실제 적용, 걸린 시간 기록, 기준을 넘으면 경고 | 공개 DB에 적용 |
| 실행 중(공개·확인용 pod) | 앱 계정의 느린 쿼리 기록, 로그 조회 기능으로 보여 줌 | `auto_explain` |

#### Jenkins: 정적 검사만

가드레일 규칙이 `src/main/resources/db/migration/V*__*.sql`과 앱 설정을 읽어, 걸리면 빌드를 실패시킵니다(작업 5, S15P31A406-345).

- **트랜잭션 밖 문장**(4의 목록): `CREATE/DROP INDEX CONCURRENTLY`, `REINDEX CONCURRENTLY`, `VACUUM`, `CREATE/DROP DATABASE`, `ALTER SYSTEM`, 트랜잭션 제어, `executeInTransaction=false`.
- **권한·구조를 바꾸는 문장**: `DROP SCHEMA`, `GRANT`, `REVOKE`, `CREATE EXTENSION`, `ALTER ROLE`. 권한은 플랫폼이 2의 기본 권한으로 주고, 확장은 앱 DB에서 쓰지 않습니다.
- **다른 스키마 참조**: `public`이 아닌 스키마 이름을 앞에 붙인 객체(예: `gscode_guard.check_size`, `other.orders`). 앱은 `public`만 씁니다.
- **`spring.jpa.hibernate.ddl-auto` 사용**: 앱 설정(`application*.yaml`·`properties`, 환경 변수 `SPRING_JPA_HIBERNATE_DDL_AUTO`)에 쓰면 실패합니다. 템플릿이 `none`으로 고정하고, 스키마는 Flyway로만 바꿉니다.
- Java 마이그레이션(`V*__*` 클래스)과 이미 공개된 마이그레이션 파일 수정(4)도 같은 단계에서 봅니다.

**`EXPLAIN ANALYZE`를 CI에서 쓰지 않는 이유**

- **쿼리를 실제로 실행합니다.** 쓰기 문장이면 데이터를 바꾸고, 느린 쿼리면 그 시간만큼 DB를 잡습니다.
- **실행 계획이 데이터 양에 따라 달라집니다.** 빈 DB나 적은 데이터로 본 계획은 공개 데이터에서의 계획과 다르므로 「느리지 않다」고 판단할 근거가 되지 못합니다.
- **실제 데이터를 CI로 가져오면 노출 위험이 있습니다.** 공개 데이터 사본을 Jenkins(빌드 로그·작업 공간)에 두면 앱 담당자 밖으로 퍼질 수 있습니다.
- 같은 이유로 빈 PostgreSQL 컨테이너에 마이그레이션을 미리 적용하는 단계도 두지 않습니다. 실제 데이터에서 실패하는 경우(제약 위반, 긴 잠금)는 잡지 못하고, 그 검증은 테스트 DB 복제본에서 합니다.

#### 확인용 배포: 실제 적용과 걸린 시간

- 테스트 DB는 공개 DB의 복제본이라(6), 확인용 배포의 마이그레이션 Job이 **공개 데이터와 같은 양에서 실제로 적용해 본 결과**입니다. 실패하면 지금처럼 확인용 배포가 실패합니다.
- 배포 플랫폼이 Job pod의 Flyway initContainer 시작·종료 시각(Argo CD API로 읽는 Kubernetes 상태)으로 걸린 시간을 재서 테스트 DB의 `app_database` 행에 남깁니다. 이미지 받기 시간이 섞이지 않게 initContainer 기준입니다. 적용할 마이그레이션이 없으면 남기지 않습니다.
- **기준 30초(제안)를 넘으면 경고**합니다. 막지는 않습니다. 공개 승인 때 같은 마이그레이션이 쓰기 잠금 안에서 돌므로(5), 잠금이 그만큼 길어질 수 있음을 알리려는 것입니다.
  - 확인용 배포 결과(DEP-06, MCP `get_pipeline_status`)와 공개 요청 화면: 「마이그레이션이 테스트 DB에서 N초 걸렸습니다. 공개 승인 때 그동안 공개 앱의 저장이 막힙니다」.
  - 승인 상세(APR-02)의 「이번 공개로 적용할 마이그레이션」 옆에 같은 시간과 경고.
- 작업 6(S15P31A406-346)에서 구현했습니다([16](#16-확인용-배포-연결-작업-6-s15p31a406-346)). 승인 상세(APR-02) 옆 표시는 공개 승인 전환(작업 7)에서 합니다.

#### 실행 중: 느린 쿼리 (pg_stat_statements)

사용자 결정(2026-10-29): RDS 로그를 CloudWatch Logs로 내보내지 않고, **`pg_stat_statements`**로 앱별 느린 쿼리를 봅니다. 추가 비용이 없고 로그 파일을 읽을 필요가 없습니다.

- `pg_stat_statements`는 파라미터 그룹 `shared_preload_libraries`에 이미 들어 있습니다(작업 1). 쿼리(정규화한 문장)마다 실행 계정(`userid`), DB, 횟수, 평균·최대·합계 시간, 행 수를 서버 전체로 모읍니다.
- 앱 계정 이름이 `app-<ID>.<env>-rw`이므로 계정으로 거르면 **앱·환경별 느린 쿼리 목록**이 나옵니다(`prod-rw` → `PROD`, `dev-rw` → `DEV`). 문장 안의 값은 `$1`처럼 바뀌어 남으므로 바인드 값·리터럴의 개인정보가 거의 남지 않습니다.
- **읽는 쪽**: 운영 관리가 주기적으로(예: 5분) 읽어 평균 또는 최대 시간이 기준(1초, 제안)을 넘은 쿼리를 모읍니다. 앱 로그 조회(LOG-01, MCP `get_app_logs`, S15P31A406-337, [ADR 0036](0036-app-logs-via-ops-internal-api.md))에 출처 `DB` 항목으로 더해 같은 문장의 횟수·최대 시간·마지막 측정 시각을 줍니다. 화면·MCP로 내보내기 전에 로그 조회와 같은 가림(`BuildLogMasker`)을 거칩니다.
- **필요한 것**
  - 읽는 DB에 `CREATE EXTENSION pg_stat_statements`(플랫폼 DB `gscode`에 한 번, 마스터 계정).
  - 다른 계정의 문장을 보려면 읽는 계정에 `pg_read_all_stats` 역할을 줍니다(`GRANT pg_read_all_stats TO <운영 관리가 쓰는 계정>`). 앱 DB의 계정은 이 역할을 받지 않습니다.
  - 통계는 서버 재시작이나 `pg_stat_statements_reset()` 때 비워집니다. 운영 관리가 직전 값과의 차이로 기간별 횟수를 셉니다.
- 파라미터 그룹의 `log_min_duration_statement`(1초)는 그대로 둡니다. RDS가 인스턴스에 사흘 보관하는 원본 로그에서 조사할 때 씁니다(CloudWatch로 내보내지 않음).
- `auto_explain`(실행 계획 기록)은 쓰지 않습니다.
- 구현은 작업 6(S15P31A406-346)의 범위였지만, 운영 관리(INT-06·LOG-01, 출처 `DB`)를 함께 바꾸는 일이라 **별도 MR로 나눴습니다**([16](#16-확인용-배포-연결-작업-6-s15p31a406-346) 「남은 일」). 그 전에 사람이 할 일은 플랫폼 DB에 `CREATE EXTENSION pg_stat_statements`(마스터 계정)와 운영 관리가 쓰는 계정에 `GRANT pg_read_all_stats`입니다.

### 15. 앱 DB 제공 모듈 (작업 3, S15P31A406-343)

배포 플랫폼의 `kr.co.gscode.deployment.appdb` 패키지입니다. 화면·REST API는 없고, 다음 작업이 부르는 **서비스 메서드**(`AppDatabaseService`)만 둡니다. 내부 API가 없으므로 API 명세에는 오류 코드(ERR-ADB-01·02)만 더했습니다.

- **기능 플래그** `APP_DB_ENABLED`(`gscode.app-db.enabled`)는 기본 `false`입니다. 꺼져 있으면 `isEnabled`가 거짓이고 다른 메서드는 `AppDbDisabledException`을 던집니다. 346·347을 운영에 릴리스할 때 켭니다.
- **구성 요소**: 자격 증명(`IamAppDbCredentials`: RDS IAM 토큰 / `PasswordAppDbCredentials`: `APP_DB_LOCAL_PASSWORD_KEY`로 만든 역할 이름의 HMAC-SHA256), DB 제공 계정 SQL(`AppDbProvisioner`), PG16 도구(`PgTools`), S3 백업(`S3AppDbBackupStore`), 용량(`AppDbCapacity` + `CloudWatchFreeStorageProbe`), pod 접속 수단(`PodIdentityWorkloadAccess` / 로컬 `KubectlSecretWorkloadAccess`), 크기 확인(`SizeGuard`, `SizeGuardMainKt`).
- **같은 앱의 작업은 부르는 쪽이 한 번에 하나씩** 부릅니다(확인용 배포와 전환은 이미 서로 막음). 메서드는 다시 불러도 같은 결과라, 중단 복구는 같은 메서드를 다시 부르면 됩니다.

| 메서드 | 하는 일 | 부르는 곳 |
| --- | --- | --- |
| `checkCapacity(n = 1)` | 1차 차단(잠금 없음). 모자라면 ERR-ADB-01, `FreeStorageSpace`를 읽지 못하면 ERR-COMMON-07 | 346 DEP-01·02, 347 APR-03, 11 DEP-13 |
| `prepareApp(appId)` | 역할 여섯 개(연결 한도, 역할별 설정, 운영 `rds_iam`·로컬 비밀번호)와 pod 접속 수단(운영 Pod Identity 연결 넷·태그 `gscode:purpose=app-db`, 로컬 Secret `app-db-dev`·`app-db-prod`) | 346: 3절 「커밋 순서」의 3단계(routing Synced·Healthy 뒤, release 커밋 전). 켜진 앱도 배포마다 불러도 됨 |
| `reserve(appId, env, deploymentId?, publishRequestId?)` | 2차 차단: advisory lock 아래 다시 계산하고 `CREATING` 행을 넣어 예약. `name`이 정해짐 | 347 `RESERVE_SPACE`(잠금 전), 11 롤백 |
| `createTestDatabase(appId, deploymentId)` | 테스트 DB: 예약 → 만들기 → 공개 DB가 있으면 잠그지 않고 복제(없으면 빈 DB). 실패하면 지우고 예약을 돌려준 뒤 예외 | 346 HOOK-01 비동기 단계 |
| `build(appDatabaseId, cloneFromId?)` | 예약한 DB를 만들고 권한·크기 확인 함수·기본 권한을 적용, 원본이 있으면 `pg_dump \| pg_restore` 뒤 권한 재적용 | 347 `CLONE` |
| `lockWrites(appId)` / `unlockWrites(appId)` | 공개 쓰기 잠금(쓰기 중인 트랜잭션은 10초 기다린 뒤 그 세션만 끊음) / 해제 | 347 `LOCK_WRITES`, 실패 처리 3, `UNLOCK_WRITES`, 11 |
| `activate(appDatabaseId)` | `CREATING` → `ACTIVE`, 같은 환경의 이전 `ACTIVE` → `RETIRED`(한 트랜잭션), 이전 행을 돌려줌 | 346: 새 확인용 pod Healthy 뒤, 347 `SWITCH_ROUTE` |
| `closeRetired(appDatabaseId)` | 교체된 DB에서 제한 계정 `CONNECT` 회수·세션 끊기(관리 계정은 그대로) | 347 `UNLOCK_WRITES` 앞부분(그다음 `unlockWrites`) |
| `recordMigrationDuration(id, ms)` | `migration_duration_ms` 기록 | 346(14절 30초 경고) |
| `discard(appDatabaseId)` | `CREATING` → DB 삭제 → `DROPPED`(백업 없음, 예약 반환) | 만들기·복제·마이그레이션 실패, 347 실패 처리 2 |
| `dropRetired(appDatabaseId)` | `RETIRED` → 공개 DB는 S3 백업(`backup/{앱 ID}/db/{DB 이름}.dump`)·`pg_restore --list` 검증 뒤 삭제, 테스트 DB는 바로 삭제 → `DROPPED`. 백업이 실패하면 지우지 않음 | 346 이전 테스트 DB, 347 6단계, 다음 정리 배치 |
| `restoreBackup(appDatabaseId, backupKey)` | 예약한 DB를 만들고 S3 백업을 복원 | 11 DEP-13 |
| `deleteApp(appId)` | 남은 앱 DB 전부·역할 여섯 개·pod 접속 수단 삭제(백업은 운영 관리가 먼저 함) | 10 INT-06 「앱 DB 삭제」(350) |
| `measureSizes()` | `pg_database_size`를 재서 `app_database.size_bytes`에 기록 | 1분 측정(주기 실행·알림은 남은 일) |

```text
reserve ─▶ CREATING ─build·createTestDatabase─▶ CREATING ─activate─▶ ACTIVE ─(다음 activate)─▶ RETIRED ─dropRetired─▶ DROPPED
               └──────── discard(만들기·복제·마이그레이션 실패, 전환에 실패한 복제본) ──────────────────────▶ DROPPED
```

- **공개 승인 전환에서의 순서(347)**: `checkCapacity` → `reserve(PROD, publishRequestId)` → `lockWrites` → `build(new, cloneFromId = 지금 공개 DB)` → release 커밋·마이그레이션·재시작 → `activate(new)` → `closeRetired(old)` → `unlockWrites` → `dropRetired(old)`. 실패하면 `discard(new)` → `unlockWrites`.
- **확인용 배포에서의 순서(346)**: (처음이면 `app.yaml` 커밋·routing 대기 뒤) `prepareApp` → `createTestDatabase` → release 커밋 → 새 pod Healthy → `activate(new)` → `dropRetired(이전 테스트 DB)`. 실패하면 `discard(new)`.
- **설정**(`gscode.app-db.*`, `.env.example`): 운영 `APP_DB_AUTH=iam`, `APP_DB_HOST`(RDS 주소), `APP_DB_RDS_INSTANCE_ID`(CloudWatch 차원), `APP_DB_EKS_CLUSTER`, `APP_DB_CONNECT_ROLE_ARN`(Terraform 출력 `app_db_connect_role_arn`), `APP_DB_BACKUP_BUCKET`(운영 관리 버킷), `AWS_REGION`. 로컬은 [로컬 통합 테스트 「앱 전용 DB」](../../03-conventions/local-e2e.md#앱-전용-db-s15p31a406-343).
- **쓰기 중인 트랜잭션 찾기**: 쓰기 잠금 때 기다릴 세션은 `pg_locks`에서 자기 트랜잭션 ID 잠금(`transactionid`, `ExclusiveLock`)을 가진 제한 계정 세션입니다. DB 제공 계정은 앱 역할의 권한을 물려받지 않아(`createrole_self_grant = 'set'`) `pg_stat_activity`의 `backend_xid`가 보이지 않지만, `pg_locks`는 누구나 읽을 수 있습니다.
- **로컬·pgaudit**: pgaudit가 없는 서버(로컬)에서는 역할에 `pgaudit.log`를 걸지 않습니다.
- **테스트**: 단위 테스트(이름·HMAC·IAM 토큰 서명·역할 설정·Pod Identity·CloudWatch·kubectl Secret은 가짜 클라이언트)와 Testcontainers PostgreSQL 16 통합 테스트(DB 만들기, 역할 권한, 크기 트리거, 쓰기 잠금, 용량 예약, 복제·백업·복원, 지우기). 복제·백업 테스트는 PG16 도구가 있어야 하므로 CI 잡 `deployment-app-db-tests`가 따로 돌립니다.
- **남은 일**(작업 3 범위 중 이 MR 밖): 1분 크기 측정의 주기 실행과 80%·한도 초과 알림, ERR-ADB-01·앱 몫 80% 관리자 알림, 「공간 정리」(`VACUUM FULL`), 복제 수를 올릴 때 제한 계정 연결 한도(`2 × 복제 수 + 1`) 바꾸기. 배포 플랫폼 운영 환경 변수와 `env.databaseServer.sizeGuard`는 S15P31A406-387에서 넣었습니다(아래 「운영 설정」).
- **운영 설정(S15P31A406-387)**: 플랫폼 앱 차트(`infra/helm/platform-apps`)의 `appDb.enabled`가 `APP_DB_ENABLED`이고 `true`로 켰습니다. 켜면 `APP_DB_AUTH=iam`, `APP_DB_HOST`(비우면 `global.db.host`), `APP_DB_PORT`, `APP_DB_RDS_INSTANCE_ID`(비우면 RDS 주소의 첫 부분), `APP_DB_EKS_CLUSTER`, `APP_DB_CONNECT_ROLE_ARN`, `APP_DB_BACKUP_BUCKET`(비우면 운영 관리 버킷)을 넣습니다. 클러스터 이름과 공용 역할 ARN(계정 ID 포함)은 `bootstrap.sh`가 Terraform 출력으로 `appDb.eksCluster`·`appDb.connectRoleArn`에 넣고, 값이 없으면 차트가 그리지 않습니다. 운영 관리 백엔드는 아직 앱 DB 백업·삭제(12절, INT-06)를 구현하지 않아 앱 DB 설정이 없습니다.

### 16. 확인용 배포 연결 (작업 6, S15P31A406-346)

15절의 모듈을 확인용 배포(DEP-01, HOOK-01, HOOK-04, DEP-06·09)에 연결했습니다.

- **켜기**: DEP-01·MCP `request_dev_deploy`의 `appDatabase`(11절). `FE_BE`만 받고(ERR-ADB-09), 공개 DB가 있으면 끄기를 거절합니다(ERR-ADB-10). 기능 플래그가 꺼져 있거나 「앱 전용 DB」 데이터 소스가 없으면 ERR-ADB-11(503)입니다. 플래그가 꺼진 서버에서는 이미 켠 앱도 테스트 DB 없이 지금처럼 배포합니다. 켜진 채 요청하면 `checkCapacity`로 1차 차단합니다.
- **HOOK-01 이후**: 웹훅은 커밋하지 않고 `DEPLOYING`으로 바로 응답하고, 트랜잭션이 커밋된 뒤 배포 플랫폼의 작업 스레드(`DevAppDatabaseDeployer`)가 15절 「확인용 배포에서의 순서」대로 진행합니다. 단계는 앱의 `develop_deploy_db_step`(`PREPARE_APP` → `CREATE_DATABASE` → `MIGRATE` → `ACTIVATE`), 실패 사유는 `develop_deploy_error`에 남깁니다([DB 변경 0012](../db-changes/0012-2026-10-29-app-develop-deploy-db-step.md), 사용자 결정 2026-10-29).
  - 커밋 순서(3절): `app.yaml`에 `appDatabase: true`가 없을 때만 먼저 커밋하고, `<앱>-routing`이 그 커밋 이후 리비전으로 Synced·Healthy가 될 때까지 5초 간격으로 최대 5분 기다린 뒤 `prepareApp`을 부릅니다. 이미 켜진 앱도 배포마다 `prepareApp`을 부릅니다(멱등). 그다음 `createTestDatabase` → release 커밋(`database: {name, env: dev}`)입니다.
  - 반영 판정: release에 `database`가 있으면, release Application의 마지막 동기화 작업이 그 커밋 이후 리비전에서 `Failed`·`Error`일 때 유예 없이 실패입니다(PreSync 마이그레이션 실패). 그 밖의 판정은 지금과 같습니다. 테스트 DB를 준비하는 동안(`PREPARE_APP`·`CREATE_DATABASE`)은 반영 판정을 하지 않습니다(app.yaml 커밋의 알림으로 끝내지 않음).
  - 반영이 끝나면(성공·실패) 다시 작업 스레드가 마이그레이션 Job(`<release Application>-migrate`)의 `migrate` 컨테이너 시작·종료 시각을 Argo CD 리소스 API로 읽어 `recordMigrationDuration`을 부르고, 성공이면 `activate` → `dropRetired(이전 테스트 DB)`, 실패면 `discard`입니다. 마이그레이션 실패는 Job 로그 끝 100줄(비밀값 가림)을 실패 사유에 붙입니다. 마이그레이션은 끝났는데 새 pod가 뜨지 못하면 단계 `ACTIVATE`의 실패입니다.
  - 앱 DB를 쓰는 배포가 실패로 끝난 뒤 나중에 반영돼도 성공으로 바로잡지 않습니다(새 테스트 DB를 지웠음).
  - **실패 정리(S15P31A406-390)**: 운영(2026-10-30)에서 지원하지 않는 앱의 Job이 600초 뒤 실패하자 Argo CD가 Job을 다시 띄웠고, 플랫폼이 실패로 끝내며 테스트 DB를 지운 뒤에도 release Application이 지운 DB를 향해 Job을 반복했으며 개발 주소는 뜨지 못한 release를 가리켜 확인용 주소가 죽었습니다. 그래서 실패로 끝낼 때(반영 판정 실패·시간 초과·마이그레이션 실패·새 버전 기동 실패) 로그를 먼저 읽은 뒤 **배포 정의를 실패 전으로 되돌리고** 테스트 DB를 지웁니다.
    - 개발 주소가 아직 그 release를 가리킬 때만, 그 release를 만든 커밋 바로 앞에 개발 주소가 가리키던 release를 되살려(배포 정의 저장소 이력에서 읽음, 환경 변수는 지금 것) 개발 주소가 가리키게 하고 실패한 release를 같은 커밋에서 지웁니다. 이전 release가 없으면 개발 주소를 비웁니다. 개발 배포 이미지도 되살린 release로 바꿉니다. 사용자 결정대로 마이그레이션이 실패해도 이전 확인용 배포와 테스트 DB는 그대로 쓸 수 있습니다.
    - 앱 DB를 쓰는 release의 반영 판정은 Degraded 유예·시간 초과에 각각 12분(Job 제한 600초 + 2분)을 더합니다. 예전에는 시간 초과(10분 + 30초)가 Job 제한과 거의 같아 Job 결과 대신 「반영되지 않음」으로 끊었습니다. 판정 때 Job이 아직 돌고 있으면 사유는 「제한 시간(600초) 안에 끝나지 않음」과 그 컨테이너 로그 끝부분입니다(단계 `MIGRATE`).
    - 공개 승인 전환(17절)의 실패 처리는 심사한 release를 테스트 DB(`env: dev`)로 되돌리고 그 테스트 DB는 지우지 않으므로, 되돌린 리비전의 Job은 있는 DB를 향해 끝나고 같은 반복이 생기지 않습니다(돌던 Job은 제한 시간 뒤 끝남). 그쪽 마이그레이션 대기(10분)가 Job 제한과 같아 로그 없이 「시간 초과」로 끝날 수 있는 점은 남은 일입니다.
  - 진행 중에 새 배포를 요청하거나 공개 심사·운영 관리 정리가 시작되면, 다음 단계에서 멈추고 만든 테스트 DB를 지웁니다. 새 배포가 release를 커밋하면 이전 배포가 남긴 `CREATING` 테스트 DB도 지워 예약을 돌려줍니다.
  - 중단 복구: 배포 플랫폼이 다시 뜨면 `PREPARE_APP`·`CREATE_DATABASE`에 있던 배포는 실패(다시 요청 안내)로 끝내고 만든 DB를 지웁니다. 반영은 끝났는데 테스트 DB를 바꾸지 못한 배포는 같은 처리를 다시 합니다. 작업 스레드는 배포 플랫폼 pod마다 있으므로 복제 수 1을 전제로 합니다.
- **DEP-02**: 「앱 전용 DB」 데이터 소스가 든 공개 요청은 저장하기 전에 `checkCapacity`로 1차 차단합니다(13절). 플래그가 꺼진 서버는 보지 않습니다.
- **DEP-06·09**: 단계 목록의 `Deploy Dev` 앞에 `App Database`(테스트 DB)를 넣고 `database`(단계·상태·마이그레이션 걸린 시간·30초 경고)를 줍니다. 준비 단계 실패는 `platformFailure`, 마이그레이션 실패는 코드 수정 요청입니다. 마이그레이션 경고는 PROJ-02 `appDatabase.migrationWarning`으로 공개 요청 화면에도 보여 줍니다.
- **포털**: 확인용 배포 화면의 「테스트 DB 사용」과 안내 문구(6절), 공개 요청 화면의 마이그레이션 경고([화면 명세](../../01-project/screens.md) DEP-01·03).
- **사람이 할 일**: DB 변경 0012 적용(배포 플랫폼 릴리스 전), Argo CD 플랫폼 계정에 `logs, get`(`infra/k8s/eks/argocd-values.yaml`을 Helm으로 다시 적용), 운영에서 켤 때 `APP_DB_ENABLED=true`와 15절 설정, 배포 정의 저장소 앱 차트(MR !10) 병합, 「앱 전용 DB」 데이터 소스 표시 이름(작업 13).
- **남은 일(S15P31A406-390)**: Jenkins 정적 검사(14절)에서 앱 DB를 켠 빌드인데 `gscode.yaml`에 지원 표시가 없으면 실패로 끝내는 일은 별도 MR입니다(파이프라인이 앱 DB 사용 여부를 받지 않음). 지금은 DEP-01이 Jenkins를 실행하기 전에 막습니다.
- **남은 일**: 느린 쿼리(14절 `pg_stat_statements`)를 운영 관리 INT-06·LOG-01에 출처 `DB`로 더하는 일은 별도 MR입니다. 승인 상세(APR-02)의 마이그레이션 시간 표시는 작업 7입니다.

### 17. 공개 승인 비동기 전환 (작업 7, S15P31A406-347)

6절 「공개 승인 전환」·「실패 처리」를 배포 플랫폼의 `AppDatabasePromoter`로 구현했습니다. 스키마는 DB 변경 0010의 `promotion_step`·`promotion_step_at`·`promotion_error`를 그대로 씁니다(새 DB 변경 없음).

- **대상**: 기능 플래그가 켜져 있고 `FE_BE` 앱이 「앱 전용 DB」 데이터 소스를 요청한 공개 요청입니다. 그 밖의 승인은 지금처럼 즉시 승격합니다(200).
- **APR-03**: 1차 용량 확인(`checkCapacity`)과 개발 주소의 release가 심사한 이미지인지 확인한 뒤 요청을 `PROMOTING`·`RESERVE_SPACE`로 두고 202로 답합니다. 앱은 아직 운영 중이 아니고, 승인 알림도 아직 보내지 않습니다. 트랜잭션이 커밋되면 작업 스레드가 15절 「공개 승인 전환에서의 순서」대로 진행합니다.
  1. `RESERVE_SPACE`: `prepareApp`(멱등) → `reserve(PROD, publishRequestId)`. 모자라면 잠그지 않고 실패입니다.
  2. `LOCK_WRITES`: 지금 공개 DB가 있으면 `lockWrites`.
  3. `CLONE`: `build(new, cloneFromId = 지금 공개 DB)`(첫 공개면 빈 DB). 제한 시간은 PG 도구 제한(`APP_DB_TOOL_TIMEOUT`, 기본 10분)입니다.
  4. `MIGRATE`: 심사한 release(`releases/<배포 ID>/values.yaml`)의 `database`를 `{새 공개 DB, env: prod}`로 바꿔 커밋합니다. 이미지는 그대로라 같은 이미지 pod가 PreSync 마이그레이션(prod-admin) 뒤 공개 계정으로 다시 뜹니다. 그 커밋 뒤에 시작한 마이그레이션 Job(`<release Application>-migrate`)이 성공하거나 그 리비전의 동기화 작업이 성공하면 `RESTART`로, 동기화 작업이 `Failed`·`Error`면 마이그레이션 실패입니다. 10분 안에 끝나지 않으면 실패입니다.
  5. `RESTART`: 그 리비전으로 release Application이 Synced·Healthy가 되면 다음 단계입니다. 10분을 넘으면 「새 버전 기동 실패」입니다. 마이그레이션 걸린 시간은 새 공개 DB의 `migration_duration_ms`에 남깁니다.
  6. `SWITCH_ROUTE`: 앱·요청 행을 잠그고 `activate(new)`(이전 공개 DB `RETIRED`), 앱을 운영 중으로(공개 이미지·데이터 소스 `granted_at`), 단계를 `UNLOCK_WRITES`로 바꾼 뒤 마지막에 routing prod를 그 release로 커밋합니다(이전 공개 release 삭제). 커밋이 실패하면 DB 쪽도 되돌려지므로 세 번 다시 해 보고, 그래도 안 되면 실패 처리합니다.
  7. `UNLOCK_WRITES`: `closeRetired(이전 공개 DB)` → `unlockWrites` → `APPROVED`, 승인 알림, 심사에 쓴 테스트 DB를 `RETIRED`로. 그 뒤 이전 공개 DB는 `dropRetired`(S3 백업·검증 뒤 삭제), 테스트 DB도 지웁니다. 지우지 못하면 다음 정리에서 다시 지웁니다. 잠금을 풀지 못하면 `PROMOTING`으로 남겨 다시 뜰 때 이어 갑니다.
- **실패 처리**(1~5단계, 6단계 커밋 실패): release의 `database`를 지금 테스트 DB(`env: dev`)로 되돌리는 커밋(`MIGRATE` 이후만) → `discard(new)` → 공개 DB가 있으면 `unlockWrites` → `PROMOTION_FAILED`(실패 단계는 그대로, 사유는 `promotion_error`) → 요청자·담당자(앱 상세)와 승인자(승인 상세)에게 「승인되었으나 {마이그레이션 실패·새 버전 기동 실패·공개 DB 준비 실패}로 거부됨」 알림(플랫폼 알림 + Teams·Outlook). 사용자 결정대로 공개 pod·공개 DB와 확인용 배포(테스트 DB)는 그대로라 제작자는 계속 테스트·개발할 수 있고, 고친 뒤 확인용 배포부터 다시 해 공개 요청을 새로 올립니다.
- **중단 복구**: 배포 플랫폼이 다시 뜨면(`ApplicationReadyEvent`) `PROMOTING` 요청마다 `SWITCH_ROUTE` 전이면 실패 처리(사유: 배포 플랫폼 재시작), 뒤면 6·7단계를 이어 갑니다. 확인용 배포(16절)와 같이 복제 수 1을 전제로 합니다.
- **막는 일**: 심사 중 판정을 `PENDING`·`PROMOTING`으로 넓혀 확인용 배포(ERR-DEP-08)·새 공개 요청·삭제·이관과 HOOK-01의 확인용 pod 교체를 막습니다. 환경 변수 쓰기(ENV-02~04)와 운영 관리 중지의 심사 취소 단계는 새 오류 ERR-ADB-12(409)입니다. 공개 요청 취소는 승인 대기가 아니라 받지 않습니다.
- **화면·MCP**: 포털 앱 상세 진행 단계(「승인됨 · 공개 전환 중」, 「승인되었으나 … 실패로 거부됨」), 승인 상세(APR-02, 전환 중 다시 읽기, 실패 사유), 공개 요청 현황(DEP-14, 실패 사유)과 승인 목록의 처리한 요청에 두 상태를 더했습니다([화면 명세](../../01-project/screens.md)). MCP `get_publish_request` 설명에 두 상태와 다음 할 일을 적었습니다.
- **테스트**: Testcontainers PostgreSQL 16 통합 테스트(`AppDatabasePromotionFlowTest`: 성공, 마이그레이션 실패, 복제 실패 뒤 잠금 해제, `CLONE`·`SWITCH_ROUTE` 중단 복구)와 단위 테스트(`DeployManifestServiceTest`: release DB 커밋, 커밋 뒤 Job만 보는 반영 판정). 복제 성공 경로는 PG 도구가 필요해 통합 테스트에서는 실패 경로만 봅니다.
- **남은 일**: 승인 상세의 「이번 공개로 적용할 마이그레이션」(`flyway_schema_history` 차이)·공개 DB 크기·1GiB 넘는 쓰기 잠금 경고, 이전 공개 DB 백업 실패 관리자 알림, 운영 관리 정리 배치의 `RETIRED` 재시도.

### 18. 롤백 (작업 11, S15P31A406-351·56)

6절 「롤백」을 배포 플랫폼의 `kr.co.gscode.deployment.rollback`(`RollbackService`, `ReleaseRollbacker`)으로 구현했습니다. 기본 롤백(앱 DB가 없는 앱, S15P31A406-56)도 아직 없어서 같은 흐름으로 함께 만들었습니다. 진행 단계와 이력은 새 테이블 `app_rollback`([DB 변경 0020](../db-changes/0020-2026-11-03-app-rollback.md))에 둡니다. 공개 요청(`publish_request`)의 전환 단계를 다시 쓰지 않은 이유는, 롤백은 심사가 아니고 요청자·데이터 소스·공개 범위가 없으며 승인 대기 목록·대시보드의 「심사 중」에 섞이면 안 되기 때문입니다.

- **버전**: 승인된 공개 요청의 산출물입니다. 같은 산출물을 다시 승인한 요청은 하나로 보고, 지금 공개 버전을 뺀 최근 5개입니다(DEP-12). 데이터 권한과 공개 범위는 되돌리지 않고 가장 최근 승인 그대로 둡니다(이전 버전이 쓰던 범위가 더 좁을 수는 있어도 넓지는 않고, 공개 범위는 승인으로만 바뀌어야 하기 때문).
- **그 버전의 백업 찾기**: `app_database`에서 `PROD`·`DROPPED`·`backup_key` 있음·90일 이내인 행 중 가장 최근 것입니다. 공개 승인 전환이 만든 행은 `publish_request_id`의 산출물로, 롤백이 복원한 행은 `deployment_id`로 이은 `app_rollback.image_name`으로 버전을 정합니다. 그래서 롤백한 뒤 다시 앞 버전으로 되돌리는 것도(롤백 때 백업한 DB) 됩니다. `app_database`의 열은 바꾸지 않았습니다.
- **DEP-13**: 앱 행을 잠그고 담당 현업자·관리자인지, 운영 관리 정리 중이 아닌지, 진행 중인 롤백(ERR-DEP-17)·공개 심사·확인용 배포가 없고 운영 중인지(ERR-DEP-18), 고를 수 있는 버전인지(ERR-DEP-19) 본 뒤, 앱 DB를 쓰면 `checkCapacity`(ERR-ADB-01)를 부르고 롤백을 기록해 202로 답합니다. 새 release 이름은 새 배포 ID(`{앱 ID}-{UUID}`)입니다.
- **작업 스레드의 순서**(15절 메서드): `prepareApp`(멱등) → `reserve(PROD, deploymentId = 새 release)` → `lockWrites` → `restoreBackup(예약, 백업 키)` → 새 release 커밋(`database: {복원 DB, env: prod}`, 환경 변수와 공용 데이터 DB `sharedData`([ADR 0041](0041-shared-data-database.md))는 지금 공개 release의 것) → PreSync 마이그레이션 Job(이미 적용된 마이그레이션이라 할 일 없음)·새 pod Healthy 대기 → 앱·롤백 행 잠금 아래 `activate(복원 DB)`·공개 이미지 변경·공개 주소 커밋(이전 공개 release 삭제) → `closeRetired(교체된 공개 DB)` → `unlockWrites` → `SUCCEEDED` → `dropRetired`(S3 백업·검증 뒤 삭제). 앱 DB가 없는 앱은 새 release 커밋 → 대기 → 주소 전환이고, 정적 앱은 주소 전환만 합니다.
- **실패 처리**(주소 전환 전): 새 release 삭제 커밋 → `discard(복원 DB)` → `unlockWrites` → `FAILED`. 지금 공개 버전·공개 DB는 그대로입니다. 새 release가 뜨지 못하는 원인(동기화 실패, 이미지 받기 실패·계속 재시작, INT-08과 같은 기준)은 기다리지 않고 바로 실패로 봅니다. 제한 시간은 10분(앱 DB를 쓰면 마이그레이션 Job까지 20분)입니다. 알림은 보내지 않습니다(요구사항에 없음). 화면이 진행 상황을 다시 읽습니다.
- **중단 복구**: 다시 뜨면(`ApplicationReadyEvent`) `SWITCH_ROUTE` 전이면 실패 처리, 뒤면 잠금 해제·정리를 이어 갑니다. 복제 수 1을 전제로 합니다(16·17절과 같음).
- **막는 일**: 롤백 중에는 주소가 가리키지 않는 새 release가 있어 다른 커밋이 지울 수 있으므로 확인용 배포·공개 요청·환경 변수 쓰기·삭제·이관·담당자 운영 중지(PROJ-16)·운영 관리 실행 정지/재개(INT-03)·실패한 release 정리(INT-13)를 ERR-DEP-17로 받지 않습니다(`RollbackGuard`). 운영 관리 작업(중지 포함)이 진행 중이면 롤백을 ERR-SVC-01로 받지 않습니다. 운영 관리 중지는 실행 정지 단계에서 다시 시도합니다.
- **화면·MCP**: 포털 앱 상세 「이전 버전으로 되돌리기」(운영 중인 앱의 담당 현업자·관리자). 앱 DB를 쓰는 앱은 확인 창에서 「그 뒤 데이터가 사라짐」 체크를 받고 앞으로 고치기(새 버전 공개)를 권합니다. 그 체크는 DEP-13 본문의 `confirmDataLoss`로 보내고 서버도 확인합니다(앱 DB를 쓰는 앱인데 없으면 400). DEP-12·13은 MCP 도구 `list_rollback_versions`·`rollback_project`로도 엽니다(사용자 결정 2026-11-03). `rollback_project`는 `destructive`·`requiresUserInteraction`이고, AI 도구가 버전과 백업 일시를 보여 주고 데이터가 사라진다고 알린 뒤 동의를 받아 부릅니다.
- **테스트**: Testcontainers PostgreSQL 16 통합 테스트 `ReleaseRollbackFlowTest`(컨테이너 앱 성공·진행 중 막기, 기동 실패, 정적 앱, 권한·선행 조건, 앱 DB 백업이 있는 버전만 고르기와 복원 실패 뒤 잠금 해제, 중단 복구)와 PG 도구가 필요한 `AppDatabaseRollbackFlowTest`(백업 복원 → 공개 DB 교체·백업, 다시 앞 버전으로, 롤백이 복원한 DB의 백업으로 다시 되돌리기, CI `deployment-app-db-tests`), 포털 `AppRollbackSection.spec.ts`.
- **이미지 보존**: 공개 승인이 커밋되면(17절 전환은 전환을 마칠 때) 승인한 ECR 산출물에 `release-{공개 요청 ID}` 태그를 붙여 ECR 수명 주기 1번 규칙이 지키게 합니다([ADR 0014](0014-gitops-deploy-repo-argocd.md#갱신-2026-11-03-공개-승인-이미지-태그-구현), S15P31A406-445). 그래서 개발 배포가 30번을 넘어도 고를 수 있는 버전의 이미지가 남습니다. 태그를 붙이지 못하면 1시간마다 최근 7일 승인 요청을 다시 확인하고, 기능 전에 승인한 요청은 소급 적용([운영 매뉴얼 10-12](../../03-conventions/aws-infra-setup.md#10-12-공개-승인-이미지-태그-소급-적용-s15p31a406-445))으로 붙입니다. 소급 적용 전에 이미 지워진 이미지(소급 결과 「이미지 없음」)의 버전으로 롤백하면 새 release가 이미지를 받지 못해 실패로 끝납니다(지금 공개 버전은 그대로).
- **남은 일**: 교체된 공개 DB의 백업이 실패해 `RETIRED`로 남은 경우의 재시도는 17절과 같이 운영 관리 정리 배치의 남은 일입니다.

## 영향

- **ADR 0011 일부 수정**: 앱 DB가 있는 앱의 승인은 즉시 끝나지 않는 비동기 전환입니다. 승인 API는 202로 답하고, 실패하면 공개 요청이 전환 실패로 끝납니다(승인을 되돌리는 502가 아님). 앱 DB가 없는 앱은 그대로입니다.
- **새 상태**(ERD 변경, 구현 MR에서 `[ERD]`):
  - `publish_request_status`에 `PROMOTING`(승인됨·전환 중), `PROMOTION_FAILED`(승인되었으나 전환 실패로 거부됨)를 더합니다. `uk_publish_request_app_pending`을 `PENDING`·`PROMOTING`으로 넓혀 전환 중에 새 요청을 막습니다.
  - `publish_request`에 전환 단계·오류(`promotion_step`, `promotion_error`)를 더합니다.
  - 새 테이블 `app_database`(앱, 환경, DB 이름, release·공개 요청, 상태(`CREATING` 포함, 이 행이 용량 예약), 백업 키, 크기·잰 시각, 만든·지운 일시)와 `app_sql_audit`.
  - 운영 관리 함수의 심사 중 판정(`PENDING` → `PENDING`·`PROMOTING`)과 `backup_target`.
- **막는 일**: 전환 중에는 확인용 배포(ERR-DEP-08 확장), 공개 요청 취소, 환경 변수 쓰기(ENV-02~04, release 커밋이 겹침), 운영 관리 중지(심사 취소 단계에서 실패해 다음 날 다시)를 받지 않습니다.
- **알림**: 전환 완료(지금 승인 알림), 전환 실패(요청자·승인자), 이전 DB 백업 실패(관리자), 앱 DB 크기 80%·한도 초과(담당자, 초과는 관리자도), 앱 DB 공간 부족 ERR-ADB-01과 앱 몫 예약 80%(관리자).
- **용량 관리**(13): RDS 하나(30GB)를 플랫폼 예약 10GB와 앱 몫 20GB로 나누고, 앱 DB마다 500MB 한도를 쓰기마다 확인합니다. 앱 DB는 최대 40개이고, 모자라면 요청 단계와 DB 제공 모듈에서 ERR-ADB-01로 막습니다. 새 오류 코드 ERR-ADB-01·02는 구현 MR에서 API 명세에 더합니다.
- **화면**: 승인 상세(APR-02)에 「이번 공개로 적용할 마이그레이션」(테스트 DB와 공개 DB의 `flyway_schema_history` 차이)과 공개 DB 크기, 앱 상세·승인 목록에 전환 중·전환 실패 표시, 확인용 배포 요청의 테스트 DB 안내 문구, 롤백 확인 창, 포털·운영 관리 SQL 콘솔, 앱 DB 크기/한도(ADB-01), 운영 관리 서비스 상세의 「공간 정리」, 앱 DB 공간 부족 오류 문구.
- **가드레일 규칙**(Jenkins 정적 검사, 14): 마이그레이션은 Flyway SQL(`V*__*.sql`)만, `ddl-auto` 사용 금지, 트랜잭션 밖 문장·`DROP SCHEMA`·`GRANT`·`REVOKE`·`CREATE EXTENSION`·`ALTER ROLE`·다른 스키마 참조 금지, 공개된 마이그레이션 수정 금지, `SPRING_DATASOURCE_*`를 코드·설정에 직접 쓰지 않음, `statement_timeout`·`gscode_guard`를 코드·마이그레이션에서 바꾸지 않음.
- **템플릿(`fullstack`)**: aws-advanced-jdbc-wrapper(IAM 플러그인, AWS SDK `rds`), Spring Boot 4의 `spring-boot-starter-flyway`·`flyway-database-postgresql`, JPA, 연결 풀 설정, 마이그레이션 전용 진입점, 쓰기 잠금 오류(`42501`)·크기 한도 오류(`GS001`) 안내, 연결 풀 최대 1, 로컬 개발용 PostgreSQL. **앱 DB가 없는 앱은 DB 설정 없이 그대로 떠야** 하며 방법은 템플릿 작업에서 정합니다. 새 라이브러리(AWS JDBC Wrapper, Flyway)는 이 ADR로 추가를 결정합니다.
- **배포 정의 저장소 차트**([배포 정의 저장소 MR !10](https://lab.ssafy.com/gscode/gscode-deploy-manifests/-/merge_requests/10))
  - 라우팅 차트: ServiceAccount 4개(`app.yaml`의 `appDatabase: true`)
  - 앱 차트: DB 환경 변수, PreSync 마이그레이션 Job(initContainer Flyway → 플랫폼 이미지로 크기 확인 트리거 붙이기, 이미지 자리만), 로컬 비밀번호 Secret `app-db-<env>` 참조
  - Argo CD 차트: `env.databaseServer`, 앱 프로젝트에 `ServiceAccount`·`batch/Job` 허용
  - 앱 DB가 없는 release의 렌더링은 그대로입니다.
- **인프라(사람이 적용)**: RDS 파라미터 그룹(`pgaudit`, 정적 파라미터라 **재부팅 필요**), `iam_database_authentication_enabled = true`, `postgresql` 로그 내보내기, 공용 IAM 역할·정책, 배포 플랫폼·운영 관리 정책, DB 제공 계정(IAM 로그인, `rds_iam` ADMIN OPTION)과 PUBLIC 회수 SQL, 객체 감사 역할 `rds_pgaudit`, 연결 수 경보, `FreeStorageSpace` 경보 2개(10GB·5GB), `temp_file_limit`·`log_min_duration_statement`·`pgaudit.log`를 DB 제공 계정이 걸 수 있게 하는 권한(`GRANT SET ON PARAMETER`), 파라미터 그룹 `log_parameter_max_length = 0`, 배포 플랫폼 역할의 `cloudwatch:GetMetricStatistics`. 저장공간 자동 확장(`max_allocated_storage`)은 **켜지 않습니다**(13).
- **마이그레이션·쿼리 검사**(14): Jenkins는 정적 검사만 하고 DB를 실행하지 않습니다. 확인용 배포 마이그레이션의 걸린 시간을 남겨 30초가 넘으면 경고하고, 실행 중에는 앱 계정의 1초 넘는 쿼리를 로그 조회(ADR 0036)에 보여 줍니다.
- **비용**: IAM 인증·Pod Identity는 무료입니다. 앱 DB는 지금 할당된 30GB 안에 두므로 저장공간 비용은 늘지 않습니다. `FreeStorageSpace` 경보·지표 조회는 무료 범위 안이고, CloudWatch Logs 수집·보관만 듭니다.
- **[ADR 0034](0034-app-env-parameter-store-external-secrets.md)**: 예약 이름 목록은 바꾸지 않습니다. `SPRING_`·`GSCODE_` 아래에 플랫폼이 넣는 이름을 두고, `DB_HOST`·`DB_USER`는 예약만 유지합니다.

### 작업 나누기 (Jira 티켓 후보)

| # | 작업 | 담당 영역 | 먼저 끝나야 하는 것 |
| --- | --- | --- | --- |
| 1 | RDS 파라미터 그룹(pgaudit)·IAM 인증 켜기, 공용 IAM 역할(세션 태그 ABAC), 배포 플랫폼·운영 관리 정책(배포 플랫폼에 `cloudwatch:GetMetricStatistics`), DB 제공 계정·PUBLIC 회수·`temp_file_limit`·`log_min_duration_statement` 권한, `log_parameter_max_length = 0`, 연결 수·`FreeStorageSpace` 경보. 저장공간 자동 확장은 켜지 않음 | 인프라(사람이 적용, 재부팅 창) | — |
| 2 | `[ERD]` 공개 요청 새 상태·전환 단계, `app_database`, `app_sql_audit`, 심사 중 판정·`backup_target` 함수 | 공통 DB | — |
| 3 | (모듈은 S15P31A406-343, 15절) 앱 DB 제공 모듈: DB·역할 만들기/지우기, 복제, 쓰기 잠금/해제, S3 백업, 자격 증명 2종(IAM·로컬 비밀번호), Pod Identity 연결, 이미지에 PG16 도구. 용량 관리(13): 잠금 아래 예약 계산(2차 차단)·`CREATING` 예약, 크기 확인 함수(`gscode_guard`), 계정 제한(문장 시간·연결 수·임시 파일), 1분 크기 측정·알림, ERR-ADB-01 관리자 알림, 「공간 정리」(`VACUUM FULL`), 트리거를 붙이는 플랫폼 이미지 | 배포 플랫폼 | 2 (운영 반영은 1) |
| 4 | 앱 차트: ServiceAccount 4개, DB 환경 변수, PreSync 마이그레이션 Job(Flyway 뒤 크기 확인 트리거 붙이기), 로컬 Secret, Pod Identity 토큰 확인 | 배포 정의 저장소 | — |
| 5 | `fullstack` 템플릿 DB 모듈(#36 공통 모듈 샘플, 연결 풀 1, `GS001` 안내, `ddl-auto` 고정)과 가드레일 규칙(Jenkins 정적 검사, 14). S15P31A406-345(마이그레이션 전용 모드·DB 없는 앱·연결 풀·IAM 접속, 규칙 G-14와 검사 버전 `policy-v1.1`, `gscode.yaml`의 `capabilities: [app-db-migrate-only]`. `GS001`·`42501` 안내와 다른 스키마 참조 검사는 남음) | 가드레일 | — (4와 병행) |
| 6 | 확인용 배포에 테스트 DB 복제·마이그레이션 연결(DEP-01·MCP `appDatabase` 파라미터, HOOK-01 비동기, DEP-06·09에 DB 단계·실패 사유, 안내 문구). DEP-01·02의 용량 확인(1차 차단, ERR-ADB-01)과 공간 부족 실패 사유. 마이그레이션 걸린 시간 기록과 30초 경고(14). S15P31A406-346([16](#16-확인용-배포-연결-작업-6-s15p31a406-346), 느린 쿼리는 남음) | 배포 플랫폼·포털 | 3, 4, 5 |
| 7 | 공개 승인 비동기 전환(APR-03 202, 상태 기계·중단 복구, 실패 처리, 알림, 승인 상세의 마이그레이션 목록, 앱 상세 표시). APR-03의 용량 재확인(1차), 쓰기 잠금 전 예약(2차)과 「앱 DB 공간 확보」 실패 단계. S15P31A406-347([17](#17-공개-승인-비동기-전환-작업-7-s15p31a406-347), 마이그레이션 목록은 남음) | 배포 플랫폼·포털 | 2, 3, 6 |
| 8 | SQL 콘솔: ADB-01·02, SQL-01·03, 포털 앱 상세 「앱 DB」 카드 | 배포 플랫폼·포털 | 2, 3 |
| 9 | 관리자 SQL 콘솔: SQL-02, 운영 관리 서비스 상세 「앱 DB」 | 배포 플랫폼·운영 관리 프론트 | 8 |
| 10 | 폐기 백업·삭제를 앱 DB 단위로(`APP_DB`, 내부 API 「앱 DB 삭제」), !232·#126 조율(나건우 님) | 운영 관리·배포 플랫폼 | 2, 3 (!232 병합 뒤) |
| 11 | (S15P31A406-351, 기본 롤백 S15P31A406-56과 함께, [18](#18-롤백-작업-11-s15p31a406-35156)) 롤백(DEP-13)에 DB 백업 복원 | 배포 플랫폼·포털 | 7 |
| 12 | 로컬 E2E 문서·스킬(비밀번호 경로, PG16 도구) | 문서·도구 | 3, 4 |
| 13 | (S15P31A406-353) 데이터 소스 표시 이름 「앱 전용 DB」, ERD 앱 타입 설명, 운영 관리 명세 9.3.5·9.3.9 갱신 | 문서·포털 | 2 |
| 14 | 느린 쿼리 기록(`log_min_duration_statement`)을 앱 로그 조회(LOG-01·INT-06, 출처 `DB`)에 보여 주기, RDS 로그 가져오는 방법 정하기(14) | 운영 관리·배포 플랫폼 | 1, 3, S15P31A406-337 |

순서: 1·2·4·5를 함께 시작 → 3 → 6 → 7 → 11. 8·9와 10·14는 3 뒤에 7과 나란히 합니다. 운영에서 실제로 쓰려면 1을 사람이 먼저 적용해야 합니다.

### 미결 사항

- [x] ~~앱 DB 크기 한도와 넘었을 때 처리. 저장공간 자동 확장을 켤지~~ → DB마다 500MB, 쓰기마다 트리거로 확인, 자동 확장은 켜지 않음(사용자 결정 2026-10-28, [13. 용량 관리](#13-용량-관리))
- [x] ~~RDS에서 DB 제공 계정이 역할에 `temp_file_limit`·`log_min_duration_statement`·`pgaudit.log`를 걸 수 있는지(`GRANT SET ON PARAMETER`)~~ → 된다. 2026-10-29 운영에서 마스터 계정으로 `GRANT SET ON PARAMETER`를 실행했고 `has_parameter_privilege`가 참(DB 변경 0010 「운영 계정 SQL」). 역할별 값을 그대로 쓴다
- [x] ~~DB 제공 계정 비밀번호를 어디에 둘지~~ → 비밀번호 없이 IAM 토큰 로그인(`rds_iam` ADMIN OPTION 때문, 2026-10-29 결정, [2](#db-제공-계정과-public-회수))
- [x] ~~RDS 로그(느린 쿼리)를 가져오는 방법~~ → CloudWatch Logs로 내보내지 않고 `pg_stat_statements`로 봄(사용자 결정 2026-10-29, [14](#14-마이그레이션쿼리-검사))
- [ ] 마이그레이션 경고 기준 30초·느린 쿼리 기준 1초는 제안값. 운영해 보고 조정
- [x] ~~연결 한도 3에 맞춘 템플릿 연결 풀과 한도를 넘은 DB의 공간을 되찾는 방식~~ → 템플릿 연결 풀 최대 1(이전 pod 1 + 새 pod 1 + SQL 콘솔 1, 복제 수를 올리면 한도도 2×복제 수+1로 함께 올림, [7](#7-연결-수)), 공간은 관리자만 운영 관리 서비스 상세 「앱 DB」의 「공간 정리」(`VACUUM FULL`)로 되찾고 담당자는 지운 뒤 관리자에게 요청([13](#13-용량-관리)). 사용자 결정 2026-10-28
- [x] ~~Pod Identity가 `automountServiceAccountToken: false`인 pod에서 동작하는지~~ → 동작함. 웹훅이 ServiceAccount 연결만 보고 별도 projected 토큰을 넣음([3](#3-접속-rds-iam-인증--eks-pod-identity), S15P31A406-344). 첫 운영 적용 때 pod에서 한 번 확인
- [x] ~~앱 DB가 없는 앱이 템플릿 DB 모듈을 켜지 않고 뜨는 방법(작업 5)~~ → `SPRING_DATASOURCE_URL`이 없으면 템플릿의 `EnvironmentPostProcessor`가 DataSource·JPA·Flyway 자동 구성을 끔. 마이그레이션 전용 모드는 앱의 빈을 읽지 않고 DataSource와 Flyway만 띄워 끝남(S15P31A406-345)
- [x] ~~`PROMOTING`·`PROMOTION_FAILED` 이름과 화면 문구 확정(작업 2·7)~~ → 이름은 그대로 확정, 전환 단계 `promotion_step`과 실패 문구 「승인되었으나 {단계} 실패로 거부됨」(S15P31A406-342, [DB 변경 0010](../db-changes/0010-2026-10-29-app-database.md))

## 정리 재시도 구현(2026-11-04, ADR 0051)

AppDatabaseRecovery가 이전 공개 DB의 백업 실패와 영속 쓰기 잠금 해제 요청을 매분 재시도합니다. 전환·롤백·Lifecycle 작업 중에는 같은 앱 행 잠금과 상태 확인으로 건너뜁니다. 중단 삭제도 RETIRED 공개 DB 백업 성공을 먼저 요구합니다. 앱 DB 선택을 제거한 승인은 테스트 DB를 그대로 공개하지 않고 거절합니다. 기존 버전에서 이미 종료된 실패의 쓰기 잠금은 자동으로 추정하지 않으며 DB 변경 0026의 운영 전환 절차를 따릅니다.
