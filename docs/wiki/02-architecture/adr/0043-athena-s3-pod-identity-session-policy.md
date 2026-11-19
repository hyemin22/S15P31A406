# 0043. Athena 테이블·오브젝트 스토리지는 공용 역할 하나에 앱별 Pod Identity 세션 정책을 넣어, 공개 승인된 앱의 공개 pod에만 준다

- 상태: 제안
- 날짜: 2026-11-03
- 결정자: 정예준(초과 사용 3겹 방지·데이터 이전은 2026-11-03 추가 결정)
- 관련: S15P31A406-443, 데이터 소스 관리(#149), [ADR 0041](0041-shared-data-database.md)(공용 데이터 DB), [ADR 0035](0035-app-database-rds-iam-versioned-clone.md)(앱 DB 역할·Pod Identity), [ADR 0014](0014-gitops-deploy-repo-argocd.md)(배포 정의 저장소)

## 배경

- 데이터 소스에서 「Athena 테이블」·「오브젝트 스토리지」를 고를 수 있지만, 등록·공개 요청·심사까지만 되고 앱에 실제 권한을 주지 않았습니다. Terraform에도 Athena 작업 그룹, Glue DB, 회사 데이터 버킷이 없었습니다(2026-11-03 확인).
- 앱 공개 pod(ServiceAccount `prod-rw`)는 이미 앱 DB 접속용 공용 역할 `gscode-app-db-connect`에 Pod Identity로 묶여 있습니다. **ServiceAccount 하나에는 연결이 하나뿐**이라 같은 연결에 Athena·S3 권한도 실어야 합니다.
- 앱마다 받은 테이블·경로가 다르므로, 공용 역할의 세션 태그(Namespace)만으로는 「앱 12는 이 폴더」를 표현할 수 없습니다.

## 검토한 선택지

1. **공용 역할 하나 + 앱별 세션 정책**: EKS Pod Identity 연결에 세션 정책(`policy`)을 넣으면 역할 권한과의 교집합만 pod가 씁니다. 배포 플랫폼은 연결만 고치고 IAM 역할·정책을 만들지 않습니다.
2. 앱마다 IAM 역할을 만든다: 흔한 방식이지만 배포 플랫폼에 `iam:CreateRole`·`PutRolePolicy` 권한이 생깁니다(지금은 일부러 주지 않음).
3. 배포 플랫폼 API가 대신 조회한다: 바로 회수되지만 모든 데이터가 플랫폼을 거쳐 플랫폼이 데이터 경로가 됩니다.

## 결정

선택지 1을 채택합니다(사용자 결정 2026-11-03). 함께 정한 것은 다음과 같습니다.

- **공개 승인된 앱의 공개 pod만 받습니다.** 확인용 pod(`dev-rw`)는 회사 데이터 대신 샘플 공용 역할로 개발용 샘플을 받습니다([ADR 0056](0056-dev-sample-datasets.md)). 공개 요청이 승인된(`app_data_source.granted_at`이 있는) 데이터 소스만, `prod-rw` 연결에만 넣습니다. 확인용 pod(`dev-*`)와 마이그레이션 Job(`prod-admin`)은 받지 않습니다([ADR 0041](0041-shared-data-database.md)과 같은 원칙).
- **Athena 테이블은 읽기만**, **오브젝트 스토리지는 세부 권한대로**(읽기 `GetObject`·`ListBucket`, 생성·수정 `PutObject`, 삭제 `DeleteObject`) 줍니다.
- **자원은 팀 계정에 둡니다**(Terraform `app-data.tf`). 관리자가 먼저 만든 버킷 `gscode-dummy-data-<계정>`·Glue DB `gscode_dummy`의 데이터를 새 이름 `gscode-data-<계정>`·`gscode_data`로 옮겨 씁니다(사용자 결정, S3 버킷·Glue DB는 이름을 바꿀 수 없어 복사, 6절). 나중에 GS칼텍스 계정으로 옮길 때는 Pod Identity의 대상 역할(`targetRoleArn`)로 계정을 넘을 수 있습니다(이번 범위 밖).
- **초과 사용은 세 겹으로 막습니다**(사용자 결정, 4절): 조회 1회 스캔 한도, 앱별 하루 과금량 한도, Athena 월 예산. 오브젝트 스토리지 업로드는 쓰기 가능한 폴더마다 용량·하루 업로드 수·파일 수 한도로 막습니다(사용자 결정).
- 백엔드가 있는 앱(`FE_BE`)만 씁니다. 앱 전용 DB를 켜지 않은 앱도 쓰고, 그때도 앱 DB 역할·연결을 함께 만듭니다(연결을 같이 쓰기 때문).

### 1. AWS 자원(Terraform `infra/terraform/platform/app-data.tf`)

| 자원 | 이름 | 내용 |
| --- | --- | --- |
| 회사 데이터 버킷 | `gscode-data-<계정>` | Athena 테이블 데이터(`data/<테이블>/`)와 오브젝트 스토리지 파일(`objects/`). 버전 관리, 이전 버전 30일 |
| 조회 결과 버킷 | `gscode-athena-results-<계정>` | 앱마다 `app-<앱 ID>/` 아래. 7일 뒤 삭제 |
| Glue DB | `gscode_data` | Athena 테이블(External Table). 관리자가 Athena에서 `CREATE EXTERNAL TABLE`로 만들고 위치는 회사 데이터 버킷 안 |
| Athena 월 예산 | `gscode-athena-monthly` | 5 USD. 80%면 메일, 100%면 공용 역할에 거부 정책 `gscode-app-data-over-budget`을 자동으로 붙임(실행 역할 `gscode-budgets-action`) |
| 공용 역할 | `gscode-app-data` | 아래 2절. 신뢰 정책은 이 계정·이 클러스터(`aws:SourceAccount`, `aws:SourceArn`)의 Pod Identity. 권한 경계 `gscode-app-data-boundary`(권한 정책과 같은 범위) |
| 업로드 차단 정책 | `gscode-app-data-upload-block` | 공용 역할에 붙은 고객 관리 정책. 배포 플랫폼이 한도를 넘은 폴더의 `s3:PutObject` 거부로 바꿈(4절). Terraform은 처음 문서만 만들고 내용 변경은 무시 |

앱 Athena 작업 그룹(`gscode-app-<앱 ID>`)은 Terraform이 아니라 배포 플랫폼이 만들고 지웁니다(4절). 배포 플랫폼 역할(가이드 버킷 역할)에는 목적 태그(`gscode:purpose=app-db`)가 붙은 연결의 `eks:UpdatePodIdentityAssociation`, 공용 역할의 `iam:PassRole`(Pod Identity에만), Glue `GetTable`(회사 데이터 Glue DB만), `gscode-app-*` 작업 그룹의 생성·수정·삭제·조회 기록 읽기를 더합니다. 비용은 [예산](../../04-team/budget.md)에 있습니다(평소 월 0.1 USD 안팎).

### 2. 권한의 두 겹

- **공용 역할(바깥 경계)**: `rds-db:connect`(`app-*.prod-rw`), 작업 그룹 `gscode-app-*`의 조회, Glue DB `gscode_data`의 읽기, 회사 데이터 버킷의 객체 읽기·쓰기·삭제, 결과 버킷 `app-*` 아래 읽기·쓰기, 두 버킷의 목록.
- **세션 정책(앱마다)**: 배포 플랫폼이 승인된 데이터 소스로 만듭니다(`DataLakePolicy`). 역할이 계정·버킷·동작을 이미 좁히므로 ARN의 리전·계정은 `*`로 줄이고, 앱마다 다른 것만 적습니다.

| 세션 정책 문장 | 내용 |
| --- | --- |
| `rds-db:connect` | 자기 공개 제한 계정 `app-<ID>.prod-rw` 하나(세션 태그를 꺼서 이름으로 적음) |
| `athena:*`, `glue:*` | 자기 작업 그룹 `gscode-app-<ID>`, Glue 카탈로그, 받은 테이블의 DB·테이블(Athena 테이블이 있을 때만) |
| 결과 경로 | 결과 버킷 `app-<ID>/` 아래 `GetObject`·`PutObject` |
| 객체 | 읽기 `GetObject`(Athena 테이블 데이터 폴더 포함), 생성·수정 `PutObject`, 삭제 `DeleteObject` |
| 목록 | 버킷마다 `ListBucket`. 버킷 전체를 읽으면 조건 없이, 아니면 읽을 경로(`s3:prefix`)만 |

- 세션 정책을 쓰려면 연결의 **세션 태그를 꺼야** 합니다(EKS 제약). 그래서 정책을 넣을 때 연결의 역할도 세션 태그에 기대지 않는 `gscode-app-data`로 바꾸고, 앱 DB 접속도 세션 정책에 자기 이름으로 적습니다. 받을 것이 없어지면 연결을 지우고 앱 DB 역할(세션 태그 켬)로 다시 만듭니다.
- 경로의 `*`·`?`·`$`는 글자 그대로 쓰도록 `${*}`·`${?}`·`${$}`로 바꿉니다.
- 세션 정책은 **2,048자**까지입니다. 넘으면 승인이 ERR-DS-05(409)입니다. 데이터 소스를 폴더로 묶거나 줄입니다. Athena 테이블 하나에 약 120자가 늘어 대략 테이블 10개 안팎이 한계입니다.

### 3. 등록 확인(DS-02·03)

- Athena 테이블의 `key`는 `테이블` 또는 `DB.테이블`(영문 소문자·숫자·밑줄)입니다. DB를 적지 않으면 `gscode_data`입니다.
- Athena 테이블은 **세부 권한이 「읽기」 하나**여야 합니다. 아니면 400(`error.fields`의 `permissions`). 기능이 꺼져 있어도 확인합니다.
- 기능이 켜져 있으면 Athena 테이블은 Glue에 있고 데이터 위치가 회사 데이터 버킷 안이어야 하고, 오브젝트 스토리지는 회사 데이터 버킷이어야 합니다. 아니면 400(`key`). 배포 플랫폼이 읽을 수 없는 다른 Glue DB의 테이블도 없는 것으로 봅니다.

### 4. 초과 사용을 막는 세 겹

조회 비용은 읽은 양에 매기지만 조회마다 최소 10MB입니다. 지금 회사 데이터(1.2MB)는 어떤 조회든 10MB라 **비용은 조회 수에 비례**합니다. 템플릿의 5분 캐시는 앱 코드라 지울 수 있어 막는 장치로 세지 않습니다.

| 겹 | 막는 것 | 어디서 | 즉시 막히나 |
| --- | --- | --- | --- |
| 1. 조회 1회 스캔 한도 **100MB** | 큰 조회 하나 | 앱 작업 그룹 설정(`bytesScannedCutoffPerQuery`). Athena가 그 조회를 실패시킴 | 예 |
| 2. 앱 하나의 하루 과금량 **5GB**(약 500건) | 한 앱의 반복 조회 | 배포 플랫폼(`AthenaUsageMeter`)이 1분마다 세고, 넘으면 그 앱 작업 그룹을 끔(`DISABLED`). 한국 시간 다음 날 다시 켬 | 예(1분 안) |
| 3. Athena 월 예산 **5 USD** | 앱 전체의 합 | AWS Budgets 동작이 공용 역할 `gscode-app-data`에 거부 정책(Athena·Glue·S3)을 붙임. 앱 DB 접속은 막지 않음 | 아니오(청구 반영이 몇 시간~하루 늦음) |

- **앱별 작업 그룹**: 배포 플랫폼이 Athena 테이블을 처음 줄 때 `gscode-app-<앱 ID>`를 만듭니다(설정 강제, 결과 위치 `app-<앱 ID>/`, 1겹 한도, CloudWatch 지표, 태그 `gscode:purpose=app-data`). 폐기(최종 삭제) 때 지웁니다. 앱별 작업 그룹이라 다른 앱의 조회 SQL도 보이지 않습니다.
- **과금량 세기(2겹)**: 작업 그룹의 조회 기록(`ListQueryExecutions`, `BatchGetQueryExecution`, 무료 API)을 최근 것부터 읽고, 끝난 조회만 Athena 요금과 같게 셉니다. 요금이 붙는 조회(DML, 실패 제외)는 읽은 양을 MB로 올림하고, 10MB보다 적으면 10MB입니다. 이미 센 조회는 기억하고, 배포 플랫폼이 다시 뜨면 오늘 기록을 다시 셉니다. 작업 그룹을 켜고 끄는 것은 이 기능뿐이라, 꺼져 있는데 오늘 과금량이 한도 아래면 켭니다(따로 상태를 저장하지 않음).
- **하루 한도 5GB의 근거**: 업무 시간 8시간 동안 조회 5종 대시보드를 5분 캐시로 열어 두면 480건이라 들어갑니다. 한 앱이 매일 한도를 다 써도 월 약 0.75 USD입니다. 한도를 넘은 앱의 조회는 `WorkGroup … is disabled`로 실패하고, 템플릿은 `AthenaQuotaExceededException`(오늘 조회 한도를 넘음, 내일 0시에 다시)으로 바꿉니다.
- **월 예산 5 USD의 근거**: 하루 한도를 매일 다 쓰는 앱이 6~7개 있어야 닿습니다. 2겹이 고장 났을 때의 마지막 안전장치입니다. 붙은 거부 정책은 저절로 떼지지 않아 사람이 원인을 확인한 뒤 뗍니다([AWS 인프라 설치](../../03-conventions/aws-infra-setup.md) 10-13).
- 한도는 설정 `DATA_LAKE_BYTES_PER_QUERY`(기본 100MB)·`DATA_LAKE_DAILY_QUOTA`(기본 5GB)와 Terraform 변수 `athena_monthly_budget_usd`(기본 5)로 바꿉니다.

#### 오브젝트 스토리지 업로드 한도

S3는 저장 용량보다 업로드 요청이 위험합니다(1,000건당 0.005 USD, 초당 10건이면 하루 약 4.3 USD). IAM에는 업로드 크기 조건이 없어 파일 하나의 크기는 막지 못하고, 폴더 단위로 막습니다.

| 한도(쓰기 가능한 폴더 하나) | 값 | 넘었을 때 최대 비용 | 풀리는 때 |
| --- | --- | --- | --- |
| 용량(지난 버전 포함) | 1GB | 월 0.023 USD | 관리자가 지우거나 지난 버전이 30일 뒤 지워져 아래로 내려갈 때 |
| 하루(한국 시간) 업로드 수 | 1,000건 | 하루 0.005 USD | 다음 날 0시 |
| 파일 수(지난 버전 포함) | 1만 개 | (세는 목록 요청을 한 번에 10번 안쪽으로 묶음) | 용량과 같음 |

- **대상**: 생성·수정 권한으로 공개 승인된 오브젝트 스토리지 데이터 소스의 폴더(같은 폴더를 여러 앱이 받아도 하나). 회사 데이터 버킷 밖은 세지 않습니다.
- **세기**: 배포 플랫폼(`UploadQuota`)이 5분마다 `ListObjectVersions`로 그 폴더의 버전을 셉니다. 업로드 한 번이 버전 하나라(버전 관리) 오늘 생긴 버전 수가 업로드 수입니다. 삭제 표시는 세지 않습니다. 목록 요청 요금은 폴더 하나에 보통 월 약 0.04 USD, 파일 수 한도에 닿아도 월 약 0.43 USD입니다.
- **막기**: 넘은 폴더를 업로드 차단 정책에 `s3:PutObject` 거부로 넣습니다(새 정책 버전, 5개를 넘으면 오래된 것부터 지움). IAM 정책은 요청마다 평가되므로 pod가 이미 받은 자격에도 곧바로 적용됩니다. 읽기·삭제는 그대로입니다. 그 폴더에 쓰는 앱은 모두 막힙니다.
- **안전장치**: 배포 플랫폼은 이 정책 하나의 버전만 바꿀 수 있고, 공용 역할의 권한 경계가 있어 허용 문장이 들어가도 권한이 넓어지지 않습니다. 한 폴더라도 세지 못하면 정책을 바꾸지 않습니다(실수로 풀지 않음). 막을 폴더가 많아 6,144자를 넘으면 회사 데이터 버킷 전체의 업로드를 막습니다.
- 한도는 `DATA_LAKE_UPLOAD_FOLDER_QUOTA`(기본 1GB)·`DATA_LAKE_UPLOAD_DAILY_LIMIT`(1000)·`DATA_LAKE_UPLOAD_MAX_FILES`(10000), 정책은 `DATA_LAKE_UPLOAD_BLOCK_POLICY_ARN`(Terraform 출력, 비우면 세지 않음)입니다. 템플릿은 파일 하나를 10MB 이하로 올리라고 안내합니다(강제는 아님).

### 5. 언제 맞추나

[ADR 0041](0041-shared-data-database.md) 3절과 같습니다.

- **공개 승인, 앱 DB 전환 없음**: 요청한 데이터 소스대로 앱 DB 역할·연결과 앱 작업 그룹을 만들고(멱등) 세션 정책을 넣은 뒤, 공개할 release(새 버전은 심사한 개발 주소의 release)에 `dataLake`를 커밋하고 그 pod가 공개 계정으로 다시 떠 Healthy가 된 뒤에 공개 주소를 바꿔 승인으로 끝냅니다(S15P31A406-564). 처음에는 공개 release에 커밋하고 바로 승인으로 끝내, 승인 뒤 몇 분 동안 공개 주소의 pod가 자격 없이 응답했습니다. 반영하지 못하면 승인 대기로, 새 pod가 뜨지 못하면 `PROMOTION_FAILED`로 끝내며 둘 다 `dataLake`와 연결을 승인 전 상태로 돌립니다([API 명세](../api-spec.md#공개-승인-비동기-반영)).
- **공개 승인, 앱 DB 전환**: 1단계 `RESERVE_SPACE`에서 세션 정책을 먼저 넣고, 4단계 `MIGRATE`에서 `database`와 함께 `dataLake`를 커밋합니다. 실패하면 release를 테스트 DB로 되돌리면서 `dataLake`를 지우고 연결을 승인 전 상태로 돌립니다.
- **주기 정리(1분)**: 데이터 소스를 가진 모든 백엔드 앱을 `granted_at` 기준으로 다시 맞춥니다. 운영 관리의 중지(회수)·재가동, 관리자의 데이터 소스 수정이 반영됩니다. 전환 중(PROMOTING)인 앱은 건너뜁니다. Glue 위치는 10분 동안 기억해 Glue 요청을 무료 범위 안에서 씁니다. EKS가 돌려준 정책과 JSON으로 비교해 같으면 고치지 않습니다.
- **롤백(DEP-13)**: 새 release는 지금 공개 release의 `dataLake`를 이어받습니다(권한은 버전이 아니라 지금 승인 상태).
- **폐기·중단 삭제**: 앱 DB 연결 삭제(목적 태그)가 이 연결도 지웁니다. 최종 삭제는 앱 작업 그룹도 지웁니다.

### 6. 앱이 받는 값

| 값 | 파일 | 적는 때 |
| --- | --- | --- |
| `dataLake: true` | `apps/<앱>/app.yaml` | 처음 받을 때. 라우팅 차트가 ServiceAccount를 만듦. 한 번 켜면 끄지 않음 |
| `dataLake: {region, workgroup, database, outputLocation}` | `releases/<배포 ID>/values.yaml` | 공개 주소의 release이고 권한을 받았을 때만 |

| 환경 변수 | 공개 pod 예 |
| --- | --- |
| `GSCODE_DATA_LAKE_REGION` | `us-east-2` |
| `GSCODE_DATA_LAKE_WORKGROUP` | `gscode-app-12` |
| `GSCODE_DATA_LAKE_DATABASE` | `gscode_data` |
| `GSCODE_DATA_LAKE_OUTPUT_LOCATION` | `s3://gscode-athena-results-<계정>/app-12/` |

비밀값은 없습니다. 자격은 pod의 Pod Identity로 받습니다.

#### 배포 정의 저장소 차트에 필요한 변경 (별도 저장소)

- 라우팅 차트: `appDatabase`·`sharedData` **또는** `dataLake: true`이면 ServiceAccount를 만듭니다.
- 앱 차트: release에 `dataLake`가 있으면 pod의 `serviceAccountName`을 `prod-rw`로 하고 위 환경 변수 넷을 넣습니다. 마이그레이션 Job에는 넣지 않습니다.

#### 템플릿(`fullstack`)

- `global/aws/DataLake`가 값이 있을 때만 Athena·S3 클라이언트를 처음 쓸 때 만듭니다. `query(sql)`은 자기 작업 그룹·DB·결과 경로로 조회하고 결과를 1만 줄까지 읽습니다. **같은 SQL은 5분 동안 기억한 결과**를 줘 조회 요금을 줄입니다. 동시에 들어온 같은 SQL은 한 번만 조회하고(single-flight), 만료 30초 전에 미리 새로 조회하며, 기억하는 결과는 약 32MB까지입니다(S15P31A406-601, [스트레스 테스트 계획](../stress-test-plan.md) 7.4). 하루 한도로 작업 그룹이 꺼지면 `AthenaQuotaExceededException`입니다. `s3()`는 받은 경로를 세부 권한대로 씁니다.
- 값이 없는 pod(확인용 배포, 로컬)는 `isAvailable == false`이고 `DataLakeUnavailableException`입니다. 앱은 그 화면을 「공개 승인 뒤에 쓸 수 있는 데이터」로 안내합니다.

### 7. 설정

| 설정 | 운영 | 로컬 E2E |
| --- | --- | --- |
| `DATA_LAKE_ROLE_ARN` 외(`gscode.data-lake.*`) | Terraform 출력 `data_lake_*`를 bootstrap.sh가 platform-apps 차트 `dataLake`에 넣음. 앱 DB 기능(`APP_DB_ENABLED`, IAM)이 켜져 있어야 함. 한도 `DATA_LAKE_BYTES_PER_QUERY`·`DATA_LAKE_DAILY_QUOTA`는 차트 `dataLake.bytesPerQuery`·`dailyQuota` | 비움(Athena가 없음). 두 종류는 등록·심사만 됨 |

### 8. 이전 데이터 옮기기

- `infra/terraform/data-lake-migrate.sh`가 `gscode-dummy-data-<계정>`의 파일을 같은 경로로 `gscode-data-<계정>`에 복사하고(관리자 조회 결과 `athena-results/`는 뺌), `gscode_dummy`의 테이블 정의를 `gscode_data`에 같은 이름으로 만들면서 위치의 버킷만 바꿉니다. 기본은 미리 보기이고 `--yes`로 실행합니다.
- 이전 버킷·Glue DB·관리자 작업 그룹 `gscode-dummy`는 지우지 않습니다. 새 쪽을 확인하고 데이터 소스를 새 테이블명으로 등록한 뒤 사람이 지웁니다. 관리자 작업 그룹의 결과 위치는 이전 버킷이라 그때 함께 바꿉니다.
- 2026-11-03 새 쪽(파일 sha256, 테이블 행 수)을 확인하고 데이터 소스를 등록한 뒤 이전 버킷과 Glue DB `gscode_dummy`를 지웠습니다. 관리자 작업 그룹 `gscode-dummy`는 결과 위치만 조회 결과 버킷의 `admin/`으로 옮겼습니다.

## 영향

- **스키마**: 플랫폼 DB의 테이블·열거형은 바뀌지 않습니다.
- **API**: DS-02·03에 Athena 읽기 전용(`permissions`)·Glue·버킷 확인(`key`) 400, APR-03에 ERR-DS-05(409) 추가. 공개 승인에 Athena·오브젝트 스토리지가 있으면 공개 pod가 다시 뜹니다(release 값이 바뀜).
- **보안**: 확인용 pod·마이그레이션 Job은 받지 않습니다. `gscode-app-data`를 연결에 넘길 수 있는 것은 배포 플랫폼뿐이고, 배포 플랫폼은 늘 세션 정책과 함께 넘깁니다.
- **운영 관리**: 백업·폐기 대상은 그대로입니다(회사 데이터는 앱 소유가 아님). 데이터 소스 화면이 Athena 테이블에 읽기만 고르게 안내합니다.

## 남는 위험·미결

- [x] Terraform `app-data.tf`를 적용했습니다(2026-11-03, `-target` 22개 추가, 변경·삭제 없음). 이전 데이터도 옮겼습니다(파일 7개 1,285,688바이트, 테이블 3개 행 수가 원본과 같음). 배포 플랫폼은 master 릴리스와 bootstrap 재실행 뒤에 값을 받아 켜집니다.
- [ ] 차트 변경(5절)이 배포 정의 저장소에 들어가기 전에는 `dataLake` 값을 적어도 pod에 환경 변수가 들어가지 않습니다.
- [ ] **회수 지연**: 세션 정책을 바꿔도 pod가 이미 받은 자격은 만료될 때까지 그대로입니다(만료 시간은 미확인). 중지는 pod를 내리므로 영향이 없지만, 관리자가 데이터 소스를 좁혔을 때는 그 사이 이전 범위가 남습니다.
- [ ] 하루 한도는 1분마다 세므로, 넘은 뒤 막힐 때까지 최대 1분 동안 더 조회할 수 있습니다(빠르게 반복하면 수십 건).
- [ ] 월 예산 거부 정책은 붙으면 저절로 떼지지 않습니다(다음 달에도 남음). 사람이 원인을 확인하고 뗍니다. AWS Budgets 동작 요금은 이 계정에 다른 예산이 없어 무료 범위로 보지만 미확인입니다.
- [ ] 업로드 한도는 5분마다 세므로, 넘은 뒤 막힐 때까지 최대 5분 동안 더 올릴 수 있습니다(초당 10건이면 약 3,000건, 0.015 USD). 파일 하나의 크기는 막지 못해, 큰 파일 하나로 폴더 용량 한도를 한 번 넘을 수 있습니다.
- [ ] 신뢰 정책의 `aws:SourceArn`(클러스터 ARN) 조건이 Pod Identity에서 그대로 오는지 apply 뒤 실제 pod로 확인합니다.
- [ ] 회사 데이터를 채우는 방법(적재 도구·주기)은 정하지 않았습니다. 지금은 관리자가 버킷에 올리고 Athena에서 테이블을 만듭니다.
