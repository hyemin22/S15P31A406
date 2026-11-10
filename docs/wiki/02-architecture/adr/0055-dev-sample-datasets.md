# 0055. 데이터 소스마다 개발용 샘플 데이터셋을 두고, 확인용 pod는 샘플에 접속하며 로컬은 샘플을 내려받는다

- 상태: 제안
- 날짜: 2026-11-10
- 결정자: 정예준
- 관련: S15P31A406-563, 데이터 소스 관리(#149), [ADR 0041](0041-shared-data-database.md)(공용 데이터 DB), [ADR 0043](0043-athena-s3-pod-identity-session-policy.md)(Athena·오브젝트 스토리지), [ADR 0035](0035-app-database-rds-iam-versioned-clone.md)(앱 DB 역할·Pod Identity), [ADR 0011](0011-promote-dev-pod-on-approval.md)(승격)

## 배경

- 회사 데이터(공용 PostgreSQL 테이블, Athena 테이블, 오브젝트 스토리지)는 공개 승인된 앱의 공개 pod(`prod-rw`)만 읽습니다(ADR 0041·0043). 심사 전 코드가 회사 데이터를 읽지 않게 하려는 원칙입니다.
- 그래서 확인용 배포와 로컬 실행에서는 템플릿의 `SharedData`·`DataLake`를 쓸 수 없습니다(`isAvailable == false`). 회사 데이터를 읽는 코드는 공개 승인 뒤에야 처음 실제로 돌고, 확인용 화면 검토에서는 그 기능을 볼 수 없습니다.
- 템플릿 AGENTS는 등록된 스키마를 보고 앱마다 가상 샘플을 지어내라고만 안내합니다. 앱마다 샘플이 다르고, 실제 연결 코드(JDBC·Athena·S3)는 검증되지 않습니다.

## 검토한 선택지

1. **샘플 DB·버킷을 실제와 같은 모양으로 두고 확인용 pod를 거기에 연결한다**: 앱 코드가 공개 때와 같은 경로로 돈다. 인프라·권한 맞추기가 늘어난다.
2. **데이터 소스에 샘플 파일만 붙이고 앱이 직접 읽게 한다**: 인프라 변경이 적지만 확인용 pod가 실제 연결 코드를 검증하지 못한다.
3. 둘 다: 샘플 DB·버킷으로 확인용 pod를 연결하고, 같은 샘플을 로컬 개발에서도 내려받게 한다.

## 결정

선택지 3을 채택합니다(사용자 결정 2026-11-10). 함께 정한 것은 다음과 같습니다.

- **샘플은 관리자(사람)가 직접 넣습니다.** 플랫폼은 샘플을 올리거나 만들지 않고, 정해진 위치에 있는 샘플을 확인용 pod에 연결하고 내려받기 주소를 줍니다. 샘플은 지어낸 값이고 GS칼텍스 제공 데이터를 넣지 않습니다.
- **세 대상 모두 지원합니다**(공용 PostgreSQL, Athena 테이블, 오브젝트 스토리지).
- **확인용 pod는 앱의 데이터 소스대로 샘플만 받습니다.** 확인용 계정(`app-<앱 ID>.dev-rw`, ServiceAccount `dev-rw`)이 받고, 회사 데이터는 지금처럼 공개 승인된 공개 pod만 받습니다.
- **오브젝트 스토리지 쓰기는 앱별 공간에만 합니다**(사용자 결정). 확인용 pod는 공용 샘플 경로를 읽기만 하고, 생성·수정·삭제는 같은 경로를 앱별 공간 아래에서 합니다. 다른 앱의 샘플을 더럽히지 않습니다.
- **로컬 개발의 공용 PostgreSQL 샘플은 샘플 DB에서 내보냅니다**(사용자 결정). 관리자는 샘플 DB만 채우면 되고, 파일과 DB가 어긋나지 않습니다.

### 1. 샘플을 두는 곳

| 데이터 소스 | 실제(공개 pod) | 샘플(확인용 pod·로컬) |
| --- | --- | --- |
| 공용 PostgreSQL + 테이블명 `t` | DB `gscode_data`의 `public.t` | DB `gscode_data_sample`의 `public.t` |
| Athena 테이블 `t`(또는 `DB.t`) | Glue DB `gscode_data`의 `t` | Glue DB `gscode_data_sample`의 `t`. 데이터 위치는 샘플 버킷 안(관례 `athena/<t>/`) |
| 오브젝트 스토리지 `gscode-data-<계정>/경로` | 회사 데이터 버킷의 `경로` | 샘플 버킷 `gscode-sample-data-<계정>`의 `objects/경로` |

- 샘플 DB `gscode_data_sample`은 공용 데이터 DB와 같은 RDS에 두고, 소유 역할도 같은 `gscode_data_owner`입니다. 관리자가 마스터 계정으로 `SET ROLE gscode_data_owner` 한 뒤 테이블을 만들고 채웁니다. 읽기 전용 세 겹(ADR 0041 1절)도 같습니다.
- Athena 샘플 테이블은 관리자가 Athena에서 `CREATE EXTERNAL TABLE gscode_data_sample.<t> … LOCATION 's3://gscode-sample-data-<계정>/athena/<t>/'`로 만듭니다. 샘플 Glue DB 하나에 테이블 이름으로만 찾으므로, 실제 데이터 소스가 다른 DB에 있어도 샘플은 이 DB에 같은 테이블 이름으로 둡니다. 확인용 pod의 기본 DB가 샘플 DB라 SQL에 DB 이름을 적지 않아야 같은 코드가 돕니다.
- 샘플 버킷 경로

| 경로 | 쓰는 곳 | 정리 |
| --- | --- | --- |
| `athena/<t>/` | Athena 샘플 테이블 데이터. 관리자가 올림 | 버전 관리, 이전 버전 30일 |
| `objects/<경로>` | 오브젝트 스토리지 샘플. 관리자가 올림. 확인용 pod는 읽기만 | 같음 |
| `apps/app-<앱 ID>/objects/<경로>` | 확인용 pod가 올리는 앱별 공간 | 7일 뒤 삭제 |
| `exports/` | 배포 플랫폼이 공용 PostgreSQL 샘플을 내보낸 CSV(4절) | 1일 뒤 삭제 |

- 샘플이 없는 데이터 소스도 있을 수 있습니다. 샘플 DB에 테이블이 없거나, Glue 샘플 테이블이 없거나 샘플 버킷 밖이면 그 데이터 소스만 건너뜁니다(경고 로그). 확인용 pod에서는 그 테이블 조회가 권한 오류로 실패하고, 내려받기(4절)는 「샘플 없음」으로 답합니다.

### 2. 확인용 pod가 받는 권한

- **대상 앱**: 백엔드가 있는 앱(`FE_BE`)이고 개발 중(`DEVELOPING`)·운영 중(`OPERATING`)인 앱입니다. 주기 정리는 이 두 상태의 앱만 고칩니다(공용 데이터·Athena와 같은 조정자 규칙). 중지·보관된 앱에 남은 샘플 권한은 그대로 두고, 폐기·중단 삭제의 앱 DB 삭제가 역할과 함께 거둡니다. 샘플이라 회사 데이터 노출은 없습니다.
- **대상 데이터 소스**: 앱의 데이터 소스(`app_data_source`) 전부입니다. 공개 승인(`granted_at`)과 관계없습니다. 프로젝트를 만들 때 고른 것과 공개 승인으로 맞춘 것입니다. 공개 요청에만 새로 넣은 데이터 소스는 승인 전까지 샘플을 받지 않습니다.
- **공용 PostgreSQL**: 샘플 DB의 그 테이블에 `SELECT`, DB `CONNECT`, 스키마 `USAGE`를 `app-<앱 ID>.dev-rw`에 줍니다. 공용 데이터 권한과 같은 코드(`SharedDataGrants`)를 계정만 바꿔 씁니다.
- **Athena·오브젝트 스토리지**: 확인용 ServiceAccount `dev-rw`의 Pod Identity 연결을 샘플 공용 역할 `gscode-app-sample-data`로 바꾸고 앱별 세션 정책을 넣습니다(ADR 0043 2절과 같은 방식). 받을 것이 없어지면 앱 DB 역할로 되돌립니다.

| 세션 정책 문장 | 내용 |
| --- | --- |
| `rds-db:connect` | 자기 확인용 계정 `app-<ID>.dev-rw` 하나 |
| `athena:*`, `glue:*` | 자기 작업 그룹 `gscode-app-<ID>`(공개 pod와 같이 씀), 샘플 Glue DB·테이블 |
| 결과 경로 | 결과 버킷 `app-<ID>/` 아래(공개 pod와 같음) |
| 읽기 | Athena 샘플 테이블 데이터, `objects/<경로>`, 앱별 공간 `apps/app-<ID>/objects/<경로>` |
| 생성·수정·삭제 | 데이터 소스 세부 권한대로, 앱별 공간 `apps/app-<ID>/objects/<경로>`에만 |

- 작업 그룹을 공개 pod와 같이 쓰므로 조회 1회 스캔 한도와 하루 과금량 한도(ADR 0043 4절)도 함께 셉니다. 샘플 공용 역할에도 Athena 월 예산 거부 정책이 붙습니다.
- **앱별 공간 업로드 한도**(한도를 두는 것은 사용자 결정 2026-11-11, 값은 설정으로 바꾸는 기본값): 확인용 pod가 쓰는 앱별 공간 `apps/app-<ID>/objects/` 하나마다 용량 **200MB**(지난 버전 포함)·하루(한국 시간) 업로드 **500건**·파일 **2,000개**(지난 버전 포함) 중 하나라도 넘으면 그 앱 공간의 업로드(`s3:PutObject`)를 막습니다. 읽기·삭제는 막지 않습니다. 회사 데이터 폴더의 한도(ADR 0043 4절)와 같은 코드로 5분마다 세고, 샘플 공용 역할에 붙은 업로드 차단 정책 `gscode-app-sample-data-upload-block`을 배포 플랫폼이 바꿉니다. 대상은 쓰기 권한(생성·수정)이 있는 오브젝트 스토리지 데이터 소스를 가진 앱입니다. 용량·파일 수는 7일 삭제와 지난 버전 1일 삭제로, 업로드 수는 다음 날 0시에 풀립니다. 막을 앱이 너무 많아 정책이 상한을 넘으면 `apps/` 아래 업로드를 모두 막습니다.
- 세션 정책이 상한(2,048자)을 넘으면 확인용 배포는 그대로 하고 샘플 권한만 주지 않습니다(경고 로그). 공개 승인과 달리 막을 단계가 아니기 때문입니다.
- 확인용 계정 `dev-rw`의 연결 한도를 3에서 **5**로 올립니다. 공개 제한 계정(ADR 0041 5절)과 같이 pod 1 + 롤링 재시작 중 새 pod 1에 앱 DB·샘플 연결 둘씩 + SQL 콘솔 1입니다. 사용자 앱 몫(ADR 0035 7절, 약 135) 안에서 봅니다.

### 3. 언제 맞추나

- **확인용 배포(HOOK-01 → 개발 주소 커밋)**: release를 커밋하기 전에 역할·pod 접속 수단을 만들고(`prepareApp`, 멱등) 샘플 권한을 맞춥니다. 실패해도 확인용 배포는 계속하고, 주기 정리가 다시 맞춥니다.
- **주기 정리**: 1분마다 대상 앱과 샘플 권한이 남은 앱을 다시 맞춥니다. 관리자가 샘플 테이블을 나중에 만들거나 데이터 소스를 고친 것, 앱 상태 변화가 이 안에 반영됩니다.
- **폐기·중단 삭제**: 앱 DB 삭제(`deleteApp`)가 역할을 지우기 전에 샘플 DB 권한도 거둡니다(공용 데이터와 같은 이유).
- 같은 앱의 권한 맞추기는 공용 데이터·Athena와 같은 조정자(`AppGrantCoordinator`)로 하나씩 합니다.

### 4. 로컬 개발: 샘플 내려받기(DS-06)

`GET /api/v1/data-sources/{dataSourceId}/sample`(로그인, MCP `get_data_source_sample`)이 데이터 소스 하나의 샘플을 돌려줍니다.

| 데이터 소스 | 응답 |
| --- | --- |
| 공용 PostgreSQL | 열 이름·타입(`columns`), 앞 20행(`preview`, 칸마다 100자). 샘플 버킷이 있으면 샘플 DB 테이블을 CSV(UTF-8, 머리글 포함, 최대 10,000행) 한 파일로 내보낸 내려받기 주소(`download`) |
| Athena 테이블 | Glue 샘플 테이블의 열 이름·타입, 데이터 위치 아래 파일을 zip 하나로 묶은 내려받기 주소 |
| 오브젝트 스토리지 | `objects/<경로>` 아래 파일을 zip 하나로 묶은 내려받기 주소 |

- **내려받기 주소는 데이터 소스마다 하나입니다.** 부를 때마다 배포 플랫폼이 파일(CSV 또는 zip, 최대 20개·50MB, 넘으면 `truncated`)을 만들어 `exports/`에 올리고, 15분 동안 쓰는 S3 presigned GET URL을 줍니다. 파일마다 주소를 주면 Pod Identity 임시 자격의 서명 주소가 길어(약 1.5KB) MCP 응답 한도(약 9KB, 본문을 두 번 담음)를 넘고, 한도를 넘으면 긴 문자열부터 잘려 주소가 깨지기 때문입니다. 같은 이유로 응답이 약 3.8KB를 넘으면 미리보기 행을 줄입니다.
- 배포 플랫폼 역할이 샘플 버킷을 읽고 `exports/`에 쓸 수 있어야 합니다.
- 샘플이 없으면 `available: false`와 이유(`unavailableReason`)입니다. 기능이 꺼져 있으면 「샘플 데이터가 설정되지 않았습니다」입니다.
- 템플릿은 내려받은 샘플을 로컬 전용 시드로 로컬 PostgreSQL·폴더에 넣습니다. 로컬 샘플 경로는 명시적인 개발 실행에만 쓰고 배포 DB·이미지에 넣지 않습니다(템플릿 AGENTS의 기존 규칙).

### 5. 배포 정의에 적는 값

확인용 release(`releases/<배포 ID>/values.yaml`)에 샘플 값을 적고, `app.yaml`에는 공개와 같은 `sharedData: true`·`dataLake: true`를 적어 ServiceAccount를 만듭니다.

```yaml
sharedData:
  database: gscode_data_sample
  env: dev
dataLake:
  region: us-east-2
  workgroup: gscode-app-12
  database: gscode_data_sample
  outputLocation: s3://gscode-athena-results-<계정>/app-12/
  env: dev
  sampleBucket: gscode-sample-data-<계정>
```

- `env`가 없으면 `prod`(지금 공개 release)입니다. `env: dev`인 값은 확인용 release에만 있습니다.
- **승격**: 공개 승인이 개발 주소의 release를 공개 주소로 올릴 때(DeployManifestService `promote`) 같은 커밋에서 `env: dev`인 `sharedData`·`dataLake`를 지웁니다. 회사 데이터 값은 지금처럼 승인 반영(ADR 0041·0043 3절)이 적습니다. 앱 DB 전환(ADR 0035 6절)은 4단계에서 공개 값으로 바꾸고, 실패해 테스트 DB로 되돌릴 때는 샘플 값도 함께 되돌립니다.

#### 배포 정의 저장소 차트에 필요한 변경 (별도 저장소)

| 차트 | 변경 |
| --- | --- |
| 앱 차트 `sharedData` | `env`(`dev`·`prod`, 기본 `prod`). 계정 `<Namespace>.<env>-rw`, 로컬 비밀번호 Secret `app-db-<env>`. `database.env`가 있으면 같아야 함 |
| 앱 차트 `dataLake` | `env`(기본 `prod`). `dev`면 `sampleBucket`이 있어야 함. 환경 변수 `GSCODE_DATA_LAKE_SAMPLE_BUCKET`, `GSCODE_DATA_LAKE_SAMPLE_WRITE_PREFIX`(`apps/<Namespace>/objects/`) 추가 |
| 앱 차트 ServiceAccount | 앱 DB가 없으면 `sharedData`·`dataLake`의 `env`로 `<env>-rw`. 둘의 `env`가 다르면 렌더링 실패 |
| 앱 차트 샘플 표시 | `env: dev`인 `sharedData`가 있으면 `GSCODE_SHARED_DATA_SAMPLE=true` |

`env`가 없는 release의 렌더링은 그대로입니다(gscode-deploy-manifests !19). 차트 변경이 들어가기 전에 샘플 값을 적으면 지금 차트가 「공개 release에만 적습니다」로 렌더링을 실패시키므로, 배포 플랫폼 설정(6절)은 차트 MR 뒤에 켭니다.

### 6. 설정

| 설정 | 운영 | 로컬 E2E |
| --- | --- | --- |
| `SAMPLE_DATA_DATABASE`(`gscode.sample-data.database`) | 운영 계정 SQL(아래)을 적용한 뒤 `gscode_data_sample` | `gscode_data_sample`(`infra/k8s/local/app-db-setup.sh`가 예시 테이블과 함께 만듦) |
| `SAMPLE_DATA_BUCKET` | Terraform 출력 `sample_data_bucket` | 비움(내려받기 주소 없이 미리보기만) |
| `SAMPLE_DATA_GLUE_DATABASE` | `gscode_data_sample`(기본) | - |
| `SAMPLE_DATA_ROLE_ARN` | Terraform 출력 `sample_data_app_role_arn` | 비움(Athena 없음) |
| `SAMPLE_DATA_UPLOAD_BLOCK_POLICY_ARN` | Terraform 출력 `sample_data_upload_block_policy_arn`. 비우면 앱별 공간 업로드 한도를 세지 않음 | - |
| `SAMPLE_DATA_UPLOAD_APP_QUOTA`·`_DAILY_LIMIT`·`_MAX_FILES` | `200MB`·`500`·`2000`(기본) | - |

- `SAMPLE_DATA_DATABASE`를 비우면 공용 PostgreSQL 샘플이 꺼집니다. 앱 DB 기능이 켜져 있어야 합니다.
- `SAMPLE_DATA_ROLE_ARN`을 비우면 Athena·오브젝트 스토리지 샘플이 꺼집니다. Athena·오브젝트 스토리지 연결(ADR 0043)이 켜져 있어야 합니다.

#### 운영 계정 SQL (사람이 한 번 적용)

마스터 계정으로 실행합니다. ADR 0041의 SQL을 먼저 적용해 `gscode_data_owner`가 있어야 합니다.

```sql
-- 기본 DB(postgres)에서
CREATE DATABASE gscode_data_sample OWNER gscode_data_owner;
REVOKE ALL ON DATABASE gscode_data_sample FROM PUBLIC;
GRANT CONNECT ON DATABASE gscode_data_sample TO gscode_app_provisioner WITH GRANT OPTION;

-- gscode_data_sample에 접속해서
ALTER SCHEMA public OWNER TO gscode_data_owner;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO gscode_app_provisioner WITH GRANT OPTION;
ALTER DEFAULT PRIVILEGES FOR ROLE gscode_data_owner IN SCHEMA public
  GRANT SELECT ON TABLES TO gscode_app_provisioner WITH GRANT OPTION;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO gscode_app_provisioner WITH GRANT OPTION;
```

- 배포 플랫폼은 DS-06 내보내기에서 DB 제공 계정으로 샘플 테이블을 `SELECT`합니다. 위 기본 권한으로 이미 받습니다.
- 되돌리기: 기능을 끄고(설정 비움) 주기 정리가 권한을 거둔 뒤 `DROP DATABASE gscode_data_sample`.

#### Terraform(`infra/terraform/platform/app-data.tf`)

| 자원 | 이름 | 내용 |
| --- | --- | --- |
| 샘플 버킷 | `gscode-sample-data-<계정>` | 1절 경로. 버전 관리, 이전 버전 30일, `apps/` 7일, `exports/` 1일 |
| Glue DB | `gscode_data_sample` | Athena 샘플 테이블 |
| 샘플 공용 역할 | `gscode-app-sample-data` | 신뢰 정책은 `gscode-app-data`와 같음. 권한 경계 `gscode-app-sample-data-boundary`. 2절 표의 바깥 경계(`app-*.dev-rw`, 작업 그룹 `gscode-app-*`, 샘플 Glue DB, 샘플 버킷 읽기, `apps/*` 쓰기·삭제, 결과 버킷 `app-*`) |
| 앱별 공간 업로드 차단 정책 | `gscode-app-sample-data-upload-block` | 샘플 공용 역할에 붙은 고객 관리 정책. 배포 플랫폼이 한도를 넘은 앱 공간의 `s3:PutObject` 거부로 바꿈. Terraform은 처음 문서만 만들고 내용 변경은 무시 |
| 배포 플랫폼 역할에 더함 | | 샘플 공용 역할 `iam:PassRole`(Pod Identity만)·`iam:GetRole`, 샘플 Glue DB `GetTable`, 샘플 버킷 목록·읽기·버전 목록, `exports/` 쓰기, 샘플 업로드 차단 정책 버전 관리 |
| 월 예산 거부 동작 | 기존 `gscode-athena-monthly` | 거부 정책을 샘플 공용 역할에도 붙임 |

비용: 샘플 버킷 저장(수 MB~수십 MB)과 확인용 Athena 조회만 늡니다. Athena는 기존 앱별 한도·월 예산 안에서 셉니다.

### 7. 템플릿(`fullstack`)

- `SharedData`: 확인용 pod에도 값이 들어오므로 `isAvailable`이 true입니다. `isSample`(환경 변수 `GSCODE_SHARED_DATA_SAMPLE`)로 화면에 「샘플 데이터」를 표시합니다.
- `DataLake`: `isSample`, 읽을 위치 `objectLocation(bucket, key)`, 쓸 위치 `uploadLocation(bucket, key)`를 둡니다. 공개 pod에서는 그대로, 확인용 pod에서는 샘플 버킷 `objects/key`, 앱별 공간 `apps/app-<ID>/objects/key`로 바꿉니다. 앱이 올린 파일을 다시 읽거나 지울 때도 `uploadLocation`을 씁니다.
- AGENTS·README: 회사 데이터를 읽는 기능은 확인용 배포에서 샘플로 확인하고, 로컬은 `get_data_source_sample`로 받은 샘플을 로컬 전용 시드로 넣는다고 안내합니다.

## 영향

- **스키마**: 플랫폼 DB(`gscode`)의 테이블·열거형은 바뀌지 않습니다. 샘플 DB `gscode_data_sample`은 운영 RDS에 사람이 위 SQL로 만듭니다.
- **API**: DS-06(`get_data_source_sample`) 추가. APR-03의 승격 커밋이 확인용 샘플 값을 지웁니다.
- **보안**: 확인용 pod는 회사 데이터에 계속 접속하지 못합니다. 샘플 공용 역할은 회사 데이터 버킷·Glue DB·`app-*.prod-rw`를 허용하지 않아, 세션 정책이 잘못 만들어져도 회사 데이터로 넘어가지 않습니다. 샘플은 지어낸 값이라 로컬 내려받기를 로그인한 누구에게나 엽니다.
- **운영**: 관리자는 데이터 소스를 등록할 때 같은 이름의 샘플을 함께 넣습니다(필수 아님). 차트 MR → Terraform apply → 운영 SQL → 설정 순서로 켭니다([AWS 인프라 설치](../../03-conventions/aws-infra-setup.md) 10-15).

## 남는 위험·미결

- [x] ~~앱별 공간 업로드는 7일 뒤 지우지만 용량·건수 한도를 세지 않습니다.~~ → 앱별 공간마다 200MB·하루 500건·파일 2,000개(기본값) 한도로 막습니다(2절, 사용자 결정 2026-11-11).
- [ ] 샘플 Glue DB가 하나라 다른 DB의 같은 이름 Athena 테이블은 샘플을 나눌 수 없습니다. 생기면 샘플 테이블 이름 규칙을 다시 정합니다.
- [ ] 공개 요청에만 넣은 새 데이터 소스는 승인 전에는 샘플을 받지 못합니다. 개발 중 데이터 소스를 바꾸는 기능이 생기면 그때 함께 맞춥니다.
