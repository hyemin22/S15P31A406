# 0040. 회사 데이터는 같은 RDS의 공용 데이터 DB에 두고, 공개 승인된 앱의 공개 제한 계정에만 데이터 소스 권한대로 테이블 권한을 준다

- 상태: 제안
- 날짜: 2026-11-03
- 결정자: 정예준
- 관련: S15P31A406-433, 데이터 소스 관리(#149), [ADR 0035](0035-app-database-rds-iam-versioned-clone.md)(앱 전용 DB, 역할·IAM 인증·연결 수), [ADR 0039](0039-stop-backup-restore-delete.md)(중단·삭제), [ADR 0014](0014-gitops-deploy-repo-argocd.md)(배포 정의 저장소)

## 배경

- 데이터 소스에서 「공용 PostgreSQL」을 고르고 「앱 전용 DB」가 아닌 권한(읽기·생성·수정·삭제)을 주면 `key`에 테이블명을 적게 되어 있습니다. 그런데 그 테이블이 있는 DB가 없고, 등록·공개 요청·심사까지만 되고 앱에 실제 권한을 주지 않았습니다(2026-11-03 확인).
- 앱이 쓸 회사 데이터를 둘 전용 DB를 만들고, 그 안의 테이블을 데이터 소스로 앱에 연결해야 합니다.
- 앱 전용 DB([ADR 0035](0035-app-database-rds-iam-versioned-clone.md))는 이미 RDS IAM 인증·EKS Pod Identity로 앱 역할(`app-<앱 ID>.<env>-<rw|admin>`)이 비밀번호 없이 접속합니다.

## 검토한 선택지

1. **같은 RDS에 공용 데이터 DB를 하나 두고 앱 역할에 테이블 권한을 준다**: 앱은 두 번째 연결로 실시간 데이터를 읽고 씁니다. IAM 토큰은 DB가 아니라 DB 사용자 단위라 IAM 정책을 바꾸지 않습니다.
2. **배포할 때 고른 테이블을 앱 DB 안으로 복사한다**: 앱이 DB 하나만 쓰지만, 쓰기를 할 수 없고 복사한 뒤로는 데이터가 최신이 아닙니다.
3. postgres_fdw로 앱 DB에서 공용 테이블을 본다: 사용자 매핑에 비밀번호가 필요해 IAM 인증과 맞지 않아 제외했습니다.

## 결정

선택지 1을 채택합니다(사용자 결정 2026-11-03). 함께 정한 것은 다음과 같습니다.

- **확인용 pod는 공용 데이터에 접속하지 못합니다.** 공개 요청이 승인된(`app_data_source.granted_at`이 있는) 데이터 소스만, 공개 제한 계정 `app-<앱 ID>.prod-rw`에만 권한을 줍니다. 심사 전 코드가 회사 데이터를 읽거나 바꾸지 않게 하는 ADR 0035의 원칙과 같습니다.
- **앱 전용 DB를 켜지 않은 앱도 씁니다.** 백엔드가 있는 앱(`FE_BE`)이면 공용 데이터만 써도 앱 DB 역할·pod 접속 수단을 함께 만듭니다.

### 1. 공용 데이터 DB

- 운영 RDS(플랫폼 DB `gscode`, 앱 DB와 같은 인스턴스)에 DB `gscode_data`를 하나 둡니다. 소유자는 로그인하지 않는 역할 `gscode_data_owner`입니다.
- 회사 데이터 테이블은 관리자(사람)가 마스터 계정으로 `SET ROLE gscode_data_owner` 한 뒤 스키마 `public`에 만들고 채웁니다. 플랫폼은 테이블을 만들거나 지우지 않고, 데이터 소스로 받은 권한을 나눠 주기만 합니다. GS칼텍스 제공 데이터는 저장소에 올리지 않습니다(로컬 예시는 지어낸 값).
- DB 제공 계정 `gscode_app_provisioner`는 소유 역할의 기본 권한으로 테이블 `SELECT`·`INSERT`·`UPDATE`·`DELETE`와 시퀀스 `USAGE`를 `WITH GRANT OPTION`으로 받아, 앱 역할에 필요한 만큼만 줍니다. 테이블을 지우거나 바꿀 수는 없습니다.
- 용량: 앱 DB 몫(20GB, ADR 0035 13절)과 별도로 플랫폼 예약 10GB 안에서 씁니다. 크게 늘어나면 예약을 다시 나눕니다.

#### 운영 계정 SQL (사람이 한 번 적용)

마스터 계정으로 실행합니다. 운영 적용 절차는 [AWS 인프라 설치](../../03-conventions/aws-infra-setup.md) 「공용 데이터 DB」에 있습니다.

```sql
-- 기본 DB(postgres)에서
CREATE ROLE gscode_data_owner NOLOGIN;
GRANT gscode_data_owner TO CURRENT_USER;  -- 마스터가 SET ROLE로 테이블을 만들 수 있게
CREATE DATABASE gscode_data OWNER gscode_data_owner;
REVOKE ALL ON DATABASE gscode_data FROM PUBLIC;
GRANT CONNECT ON DATABASE gscode_data TO gscode_app_provisioner WITH GRANT OPTION;

-- gscode_data에 접속해서
ALTER SCHEMA public OWNER TO gscode_data_owner;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO gscode_app_provisioner WITH GRANT OPTION;
ALTER DEFAULT PRIVILEGES FOR ROLE gscode_data_owner IN SCHEMA public
  GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO gscode_app_provisioner WITH GRANT OPTION;
ALTER DEFAULT PRIVILEGES FOR ROLE gscode_data_owner IN SCHEMA public
  GRANT USAGE ON SEQUENCES TO gscode_app_provisioner WITH GRANT OPTION;
-- 이미 있던 테이블(소유 역할이 만든 것)
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO gscode_app_provisioner WITH GRANT OPTION;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA public TO gscode_app_provisioner WITH GRANT OPTION;
```

- 되돌리기: 앱 역할 권한은 배포 플랫폼이 거두므로(아래 3) 기능을 끈 뒤 `DROP DATABASE gscode_data`, `DROP ROLE gscode_data_owner`입니다. 데이터가 사라지므로 백업 뒤에만 합니다.
- IAM·Terraform은 바꾸지 않습니다. 공용 역할 `gscode-app-db-connect`는 이미 `dbuser:<RDS 리소스 ID>/app-*.prod-rw`에 `rds-db:connect`를 허용하고, DB 제공 계정도 IAM 토큰으로 로그인합니다.

### 2. 데이터 소스와 권한

| 데이터 소스 | 공용 데이터 DB 권한 |
| --- | --- |
| 공용 PostgreSQL(`SHARED_RDBMS`) + 테이블명(`key`) + 읽기·생성·수정·삭제 | `public.<key>`에 `SELECT`·`INSERT`·`UPDATE`·`DELETE`. 생성이 있으면 그 테이블 컬럼의 시퀀스(`serial`·identity)에 `USAGE` |
| 공용 PostgreSQL + 테이블명 없음 + 「앱 전용 DB」 | 앱 전용 DB(ADR 0035). 공용 데이터 아님 |
| 공용 PostgreSQL + 테이블명 + 「앱 전용 DB」가 섞임 | 이전 방식의 앱 전용 테이블(운영 관리 백업 대상). 공용 데이터 아님 |

- 권한이 하나라도 있으면 DB `CONNECT`와 스키마 `USAGE`를 함께 주고, 없으면 거둡니다.
- 같은 테이블을 가리키는 데이터 소스가 여럿이면 권한을 합칩니다. 수정·삭제의 `WHERE`에는 읽기 권한이 필요하므로 관리자는 보통 읽기를 함께 줍니다.
- **등록 확인**(DS-02·03): 기능이 켜져 있으면 테이블명이 있는 공용 PostgreSQL(앱 전용 DB 권한 없음)은 공용 데이터 DB 스키마 `public`에 그 테이블(뷰 포함)이 있어야 합니다. 없으면 400(`error.fields`의 `key`)입니다. 이름은 대소문자를 그대로 봅니다.
- 관리자가 데이터 소스의 세부 권한을 바꾸면 그 데이터 소스를 승인받은 앱의 실제 권한도 다음 정리(아래 3)에서 바뀝니다. 승인 당시 권한을 따로 남기지 않습니다(`publish_request_data_source`에 권한 칸이 없음).

### 3. 언제 권한을 맞추나

- **공개 승인(APR-03), 앱 DB 전환 없음**: 앱의 데이터 소스를 승인한 것으로 맞춘 뒤, 공용 데이터가 있으면 역할·pod 접속 수단을 만들고(`prepareApp`, 멱등) 권한을 맞추고 공개 release에 `sharedData`를 커밋합니다. 없으면 권한을 거두고 값을 지웁니다. 같은 트랜잭션이라 공용 데이터 DB에 접속하지 못하면 ERR-COMMON-07(502)로 승인하지 않습니다.
- **공개 승인, 앱 DB 전환(ADR 0035 6절)**: 1단계 `RESERVE_SPACE`에서 요청한 데이터 소스대로 권한을 먼저 주고, 4단계 `MIGRATE`에서 `database`와 함께 `sharedData`를 커밋합니다. 새 pod가 뜰 때 접속할 수 있어야 하기 때문입니다. 전환이 실패하면 release를 테스트 DB로 되돌리면서 `sharedData`를 지우고 권한을 승인 전 상태로 돌립니다.
- **주기 정리**: 배포 플랫폼이 1분마다 승인된 공용 데이터가 있는 앱과 공용 데이터 DB에 권한이 남은 앱을 모두 `granted_at` 기준으로 다시 맞춥니다. 운영 관리의 중지(권한 회수, `granted_at` 비움)·재가동(재부여), 관리자의 권한 수정, 승인 직후 경쟁이 이 안에 반영됩니다. 전환 중(PROMOTING)인 앱은 건너뜁니다. 받을 권한이 있는데 역할이 없으면(중단 삭제로 지운 뒤) 역할부터 만듭니다.
- **폐기·중단 삭제**: 다른 DB에 권한이 남은 역할은 `DROP ROLE`이 실패하므로, 앱 DB 삭제(`deleteApp`)가 역할을 지우기 전에 공용 데이터 권한을 모두 거둡니다.
- 같은 앱의 권한 맞추기는 공용 데이터 DB의 advisory lock(`SDGR`, 앱 ID)으로 하나씩 합니다. 다시 불러도 결과가 같습니다.

### 4. 앱이 받는 값

배포 플랫폼은 배포 정의 저장소에 다음 값만 적고, 차트가 환경 변수로 바꿉니다. 비밀값은 없습니다.

| 값 | 파일 | 적는 때 |
| --- | --- | --- |
| `sharedData: true` | `apps/<앱>/app.yaml` | 공용 데이터를 처음 받을 때. 한 번 켜면 끄지 않음 |
| `sharedData: {database: gscode_data}` | `releases/<배포 ID>/values.yaml` | 공개 주소의 release이고 공용 데이터 권한을 받았을 때만. 확인용 배포의 release에는 적지 않음 |

| 환경 변수 | 공개 pod 예 | 비고 |
| --- | --- | --- |
| `GSCODE_SHARED_DATA_URL` | `jdbc:aws-wrapper:postgresql://<RDS>:5432/gscode_data?wrapperPlugins=iam&sslmode=require` | 로컬은 `…?wrapperPlugins=`(앱 DB와 같은 `env.databaseServer`) |
| `GSCODE_SHARED_DATA_USERNAME` | `app-12.prod-rw` | 공개 제한 계정 |
| `GSCODE_SHARED_DATA_PASSWORD` | (운영은 넣지 않음) | 로컬 E2E만. Secret `app-db-prod`의 `rw-password` |

#### 배포 정의 저장소 차트에 필요한 변경 (별도 저장소)

이 저장소는 값만 적습니다. 차트(`gscode-deploy-manifests`)에 다음이 필요합니다.

- 라우팅 차트: `appDatabase: true` **또는** `sharedData: true`이면 ServiceAccount를 만듭니다. `sharedData`만 켠 앱은 `prod-rw` 하나면 되지만 넷을 모두 만들어도 됩니다.
- 앱 차트: release에 `sharedData`가 있으면 pod의 `serviceAccountName`을 `prod-rw`로 하고(앱 DB가 `env: prod`면 이미 같음) 위 환경 변수 셋을 넣습니다. `database`가 없어도 그립니다. 마이그레이션 Job에는 넣지 않습니다.
- `sharedData`가 없는 release의 렌더링은 그대로입니다.

ServiceAccount가 release pod보다 늦게 생기면 ReplicaSet이 pod 만들기를 다시 시도합니다. Pod Identity 연결은 승인 때 커밋보다 먼저 만듭니다.

#### 템플릿(`fullstack`)

- `global/db/SharedData`가 위 값이 있을 때만 HikariCP 풀(최대 1, 처음 쓸 때 연결)과 `JdbcClient`를 만듭니다. DataSource 빈으로 등록하지 않아 앱 DB(JPA) 자동 구성에 영향이 없습니다.
- 값이 없는 pod(확인용 배포, 로컬)는 `isAvailable == false`이고 `jdbcClient()`가 `SharedDataUnavailableException`을 던집니다. 앱은 그 화면을 「공개 승인 뒤에 쓸 수 있는 데이터」로 안내합니다.

### 5. 연결 수

- 공개 제한 계정 `prod-rw`의 연결 한도를 3에서 **5**로 올립니다(pod 1 + 롤링 재시작 중 새 pod 1에 앱 DB·공용 데이터 연결 둘씩 + SQL 콘솔 1). 확인용 `dev-rw`는 3 그대로입니다. 한도는 역할 단위라 두 DB의 연결을 합쳐 셉니다.
- 공용 데이터를 쓰는 앱은 평소 연결이 앱마다 하나 늘어납니다. ADR 0035 7절의 사용자 앱 몫(약 135) 안에서 봅니다.

### 6. 설정

| 설정 | 운영 | 로컬 E2E |
| --- | --- | --- |
| `APP_DB_SHARED_DATA_DATABASE`(`gscode.app-db.shared-data-database`) | 운영 계정 SQL을 적용한 뒤 `gscode_data`(platform-apps 차트 `appDb.sharedDataDatabase`). 기본은 비어 있음 | `gscode_data`. `infra/k8s/local/app-db-setup.sh`가 DB·소유 역할·예시 테이블 `sample_station_sales`와 함께 넣음 |

비우거나 앱 DB 기능(`APP_DB_ENABLED`)이 꺼져 있으면 아무것도 하지 않고, 데이터 소스는 지금처럼 등록·심사만 됩니다.

## 영향

- **스키마**: 플랫폼 DB(`gscode`)의 테이블·열거형은 바뀌지 않습니다. 새 DB `gscode_data`와 역할 `gscode_data_owner`는 운영 RDS에 사람이 위 SQL로 만듭니다.
- **API**: DS-02·03에 테이블 확인(400) 추가. APR-03은 공용 데이터를 승인하면 공개 pod가 다시 뜹니다(release 값이 바뀜).
- **보안**: 확인용 pod·마이그레이션 Job은 공용 데이터에 접속하지 못합니다. 앱 역할은 받은 테이블의 DML만 할 수 있고 DDL·`TRUNCATE`는 못 합니다. 감사는 앱 DB와 같이 역할별 pgaudit(`ddl, role`) 범위이고, 공용 데이터 읽기는 남지 않습니다.
- **운영 관리**: 백업·폐기 대상은 그대로입니다(공용 데이터 테이블은 앱 소유가 아니라 지우지 않음).

## 남는 위험·미결

- [ ] 차트 변경(4절)이 배포 정의 저장소에 들어가기 전에는 `sharedData` 값을 적어도 pod에 환경 변수가 들어가지 않습니다. 차트 MR 뒤 운영에서 켭니다.
- [ ] 운영 관리 재가동 뒤 공용 데이터만 쓰는 앱의 역할·Pod Identity 연결이 중단 삭제로 지워졌다면, 주기 정리가 다시 만들지만 이미 뜬 pod에는 자격이 없어 한 번 다시 띄워야 합니다.
- [ ] 공개 롤백(DEP-13)이 공용 데이터를 받기 전의 release로 돌아가면 그 release에는 `sharedData`가 없어 공개 pod가 공용 데이터에 접속하지 못합니다. 권한은 주기 정리가 맞추지만 release 값은 다음 공개 승인 때 다시 적힙니다.
- [ ] 회사 데이터를 채우는 방법(적재 도구·주기)은 정하지 않았습니다. 지금은 관리자가 마스터 계정으로 넣습니다.
