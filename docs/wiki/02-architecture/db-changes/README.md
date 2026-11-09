# DB 변경 이력

인증 서버·배포 플랫폼·운영 관리가 함께 쓰는 PostgreSQL 16 DB의 스키마 변경을 버전별로 적습니다([ADR 0026](../adr/0026-shared-db-schema-source-and-versioned-changes.md)).

- **스키마 원본** [`common/db/schema.sql`](../../../../common/db/schema.sql): 최신 스키마 전체입니다. 빈 DB(로컬 compose, Testcontainers, 새 운영 DB)를 만들 때 한 번 실행합니다.
- **버전 문서**(이 폴더): 이미 있는 DB를 한 버전씩 올리는 up SQL과 되돌리는 down SQL, 바뀌는 이유, 운영 적용 상태를 적습니다. 운영 RDS에는 사람이 이 up SQL을 수동으로 적용합니다. 앱은 운영에서 DDL을 실행하지 않습니다.
- **[ERD](../erd.md)**: 테이블·컬럼·관계의 그림과 표(지금 모습)를 둡니다. 변경 이력과 SQL은 이 폴더에 둡니다.

## 목록

상태: ✅ 적용됨 · 📅 계획(운영에 아직 적용하지 않음)

| 버전 | 날짜 | 제목 | 담당자 | 운영 적용 상태 |
| --- | --- | --- | --- | --- |
| [0001](0001-2026-10-27-baseline.md) | 2026-10-27 | 기준선: 운영 RDS 스키마(배포 플랫폼·인증 서버) | 정예준 (yejun614) | ✅ 적용됨(2026-10-23 `db-init.sh`, `app_daily_access`는 2026-10-27 확인) |
| [0002](0002-2026-10-27-ops-objects.md) | 2026-10-27 | 운영 관리 전용 객체 추가 | 정예준 (yejun614) | ✅ 적용됨(2026-10-27 `db-init.sh --seed`) |
| [0003](0003-2026-10-27-app-thumbnail.md) | 2026-10-27 | 앱 썸네일 이미지 키 추가(`app.thumbnail_key`) | 정예준 (yejun614) | ✅ 적용됨(2026-10-27 `db-init.sh --seed`) |
| [0004](0004-2026-10-27-app-develop-deploy-status.md) | 2026-10-27 | 앱의 최근 확인용 배포 상태 추가(`app.develop_deploy_status`, `app.develop_deployment_id`) | 정예준 (yejun614) | ✅ 적용됨(2026-10-28 `db-init.sh --seed`) |
| [0005](0005-2026-10-27-app-favorite.md) | 2026-10-27 | 앱 즐겨찾기 테이블 추가(`app_favorite`) | 정예준 (yejun614) | ✅ 적용됨(2026-10-28 `db-init.sh --seed`) |
| [0006](0006-2026-10-28-two-stage-cleanup.md) | 2026-10-28 | 정리 2단계: 폐기 예고 이벤트(`DISPOSE_NOTIFIED`)와 정리 판정 함수 변경 | 나건우 (raddu) | ✅ 적용됨(2026-10-28 `db-init.sh --seed`) |
| [0007](0007-2026-10-28-member-sso-subject-tenant.md) | 2026-10-28 | 데이터 변경(스키마 그대로): 회원 식별자 `member.sso_subject`를 `<tid>:<oid>`로 | 정예준 (yejun614) | ✅ 적용됨(2026-10-29 `db-init.sh --seed`) |
| [0008](0008-2026-10-28-dispose-backup-made-on.md) | 2026-10-28 | 폐기 백업 삭제일을 백업을 만든 날 기준으로(`ops_app_lifecycle`) | 나건우 (raddu) | ✅ 적용됨(2026-10-29 `db-init.sh --seed`) |
| [0009](0009-2026-10-29-restore-disposed-and-purge.md) | 2026-10-29 | 비활성 앱 백업 복구와 최종 정리: `PURGED` 이벤트, `ops_app_restorable`, `ops_app_lifecycle.restorable` | 나건우 (raddu) | ✅ 적용됨(2026-10-29 `db-init.sh --seed`) |
| [0010](0010-2026-10-29-app-database.md) | 2026-10-29 | 앱 전용 DB: 공개 승인 전환 상태(`PROMOTING`·`PROMOTION_FAILED`), `app_database`, `app_sql_audit`, 정리 판정 함수(심사 중·`APP_DB`), DB 제공 계정 SQL | 정예준 (yejun614) | ✅ 적용됨(2026-10-29 `db-init.sh --seed`) |
| [0011](0011-2026-10-29-backup-target-keyless-tables.md) | 2026-10-29 | 테이블명 없는 앱 전용 테이블과 `FE_BE_DB`는 비활성화 백업 대상에서 빼기(`ops_app_lifecycle`) | 나건우 (raddu) | ✅ 적용됨(2026-10-29 `db-init.sh --seed`) |
| [0012](0012-2026-10-29-app-develop-deploy-db-step.md) | 2026-10-29 | 확인용 배포의 테스트 DB 단계와 실패 사유(`app.develop_deploy_db_step`, `app.develop_deploy_error`) | 정예준 (yejun614) | ✅ 적용됨(2026-10-30 `db-init.sh --seed`) |
| [0013](0013-2026-10-29-member-profile-from-display-name.md) | 2026-10-29 | 표시 이름에서 이름·사번·부서 저장: 부서 추가·사번 NULL 허용·전역 고유 인덱스 제거 | 유정균 (ujklove1217) | ✅ 적용됨(2026-10-30 `db-init.sh --seed`) |
| [0014](0014-2026-11-02-app-develop-healthy-deployment.md) | 2026-11-02 | 확인용 주소에서 마지막으로 정상 기동한 release(`app.develop_healthy_deployment_id`) | 정예준 (yejun614) | ✅ 적용됨(2026-11-02 `db-init.sh --seed`) |
| [0015](0015-2026-10-30-stop-backup-delete.md) | 2026-10-30 | 중단 때 앱 DB 백업·삭제, 미접속 30일 중단·중단 90일 삭제와 7일 전 예고(`BACKUP_DELETED`·`EXECUTION_RESUMED`·`EXECUTION_STOPPED`, `ops_app_lifecycle`) | 나건우 (raddu) | ✅ 적용됨(2026-11-02 `db-init.sh --seed`, 정예준) |
| [0016](0016-2026-11-02-stopped-app-redeploy-dispose-date.md) | 2026-11-02 | 중단 중 확인용 배포를 하면 삭제 예정일 미루기(`ops_app_lifecycle`) | 정예준 (yejun614) | ✅ 적용됨(2026-11-02 `db-init.sh --seed`, 0015 다음) |
| [0017](0017-2026-11-02-publish-access-scope.md) | 2026-11-02 | 공개 요청의 공개 범위(`publish_request.access_company_wide`, `publish_request_access_department`, `publish_request_access_member`) | 정예준 (yejun614) | ✅ 적용됨(2026-11-02 `db-init.sh --seed`, 0016 다음) |
| [0018](0018-2026-11-02-app-access-scope-functions.md) | 2026-11-02 | 공개 범위 판정 함수(`app_access_publish_request`, `app_access_allowed`) | 정예준 (yejun614) | ✅ 적용됨(2026-11-02 `db-init.sh --seed`, 0017 다음) |
| [0019](0019-2026-11-02-data-source-schema.md) | 2026-11-02 | 데이터 소스의 데이터 모양과 오브젝트 스토리지 경로(`data_source.data_schema`, `data_source.data_schema_format`, `key` 1100자) | 정예준 (yejun614) | ✅ 적용됨(2026-11-02 `db-init.sh --seed`, 0018 다음) |
| [0020](0020-2026-11-03-app-rollback.md) | 2026-11-03 | 공개 버전 롤백(`app_rollback`, `app_rollback_status`, `app_rollback_step`) | 정예준 (yejun614) | ✅ 적용됨(2026-11-03 `db-init.sh --seed`, 0019 다음) |
| [0021](0021-2026-11-03-inquiry.md) | 2026-11-03 | 문의 게시판(`inquiry`, `inquiry_reply`, `inquiry_type`, `inquiry_status`, `inquiry_source`) | 송현규 (songhyeongyu) | ✅ 적용됨(2026-11-03 `db-init.sh --seed`, 정예준, 0020 다음) |
| [0022](0022-2026-11-03-member-project-limit.md) | 2026-11-03 | 회원별 프로젝트 상한(`member.project_limit`) | 정예준 (yejun614) | ✅ 적용됨(2026-11-03 `db-init.sh --seed`, 0021 다음) |
| [0023](0023-2026-11-03-governance-rag.md) | 2026-11-03 | 거버넌스 RAG: pgvector 확장, 정책 문서 청크(`rag_chunk`) | 강민수 (minsu42) | ✅ 적용됨(2026-11-04 확장은 마스터 계정 · `db-init.sh --seed`, 정예준, 0025 다음) |
| [0024](0024-2026-11-04-inquiry-attachment.md) | 2026-11-04 | 문의 첨부(`inquiry_attachment`) | 송현규 (songhyeongyu) | ✅ 적용됨(2026-11-04 `db-init.sh --seed`, 정예준, 0022 다음 · 0023 미적용) |
| [0025](0025-2026-11-04-publish-review-results.md) | 2026-11-04 | 공개 요청 보안 검사 결과(`publish_request.trivy_result`, `publish_request.rag_result`) | 정예준 (yejun614) | ✅ 적용됨(2026-11-04 `db-init.sh --seed`, 정예준, 0024 다음 · 0023 미적용) |
| [0026](0026-2026-11-04-lifecycle-safety-and-collection-health.md) | 2026-11-04 | 수집 점검·앱 DB 복구 상태와 Lifecycle 안전성 | 운영 관리(확정 필요) | ✅ 적용됨(2026-11-09 `db-init.sh --seed`, 정예준, 0025 다음 · 0027과 함께) |
| [0027](0027-2026-11-05-collection-gap-anchor.md) | 2026-11-05 | 수집 공백 판정이 범위 직전 점검을 기준점으로 읽음(`ops_access_collection_gaps`) | 나건우 (raddu) | ✅ 적용됨(2026-11-09 `db-init.sh --seed`, 정예준, 0026 바로 다음) |

## 작성 규칙

스키마(테이블·컬럼·열거형·인덱스·제약·함수·트리거)를 바꾸는 MR은 다음을 지킵니다.

1. **원본과 버전 문서를 같은 MR에서** 고칩니다. `common/db/schema.sql`을 고치고, 이 폴더에 다음 순번의 문서를 더하고, 위 목록에 한 줄을 추가합니다. 표가 바뀌면 [ERD](../erd.md)도 고칩니다.
2. **파일 이름**은 `NNNN-YYYY-MM-DD-짧은-영문-제목.md`입니다(예: `0003-2026-11-02-app-owner-history.md`). 순번은 4자리로 하나씩 올리고, 날짜는 문서를 쓴 날입니다. 병합 전에 다른 MR이 같은 순번을 먼저 쓰면 번호를 올립니다.
3. **필수 항목**: 문서 머리에 날짜, **담당자**(필수, 이 변경을 책임지고 운영 적용까지 챙기는 사람. 이름과 lab.ssafy.com GitLab 아이디를 `이름 (아이디)` 형식으로 적습니다. 아이디 앞에 @를 붙이지 않습니다(GitLab 알림 방지). 이메일은 적지 않습니다), 관련 티켓, 운영 적용 상태를 적고, 본문에 다음 절을 둡니다.
   - **무엇이 왜 바뀌나**: 바뀌는 객체와 이유, 영향받는 모듈.
   - **up**: 바로 앞 버전까지 적용된 DB에 그대로 실행할 수 있는 SQL입니다. `BEGIN;`…`COMMIT;`으로 묶고, 가능하면 다시 실행해도 같은 결과가 되게(`IF NOT EXISTS`, `CREATE OR REPLACE` 등) 씁니다. 큰 테이블에 오래 잠금이 걸리는 문장은 따로 적습니다.
   - **down**: up을 되돌리는 SQL입니다. 되돌릴 수 없는 부분(데이터 삭제, 형 변환 손실, 열거형 값 제거 등)은 이유를 적습니다.
   - **운영 적용 상태**: 「📅 계획: 언제, 무엇 전에 적용할지」 또는 「✅ 적용됨: YYYY-MM-DD, 적용한 사람, 방법」.
4. **검증**: 빈 PostgreSQL 16에서 「이전 원본 + up」과 「새 원본」을 각각 적용해 `pg_dump --schema-only` 결과가 같은지, up 뒤 down을 실행하면 이전과 같은지 확인하고 MR에 결과를 적습니다.
5. **운영에 적용한 버전의 SQL은 고치지 않습니다.** 고칠 것이 있으면 새 버전을 더합니다. 적용 상태와 오타 수정만 예외입니다.
6. **앱과의 순서**: 테이블·열을 더하는 변경은 그것을 쓰는 앱을 릴리스하기 전에 적용하고, 지우는 변경은 앱이 더 이상 쓰지 않게 릴리스한 뒤 적용합니다. 순서를 버전 문서의 운영 적용 상태에 적습니다.
7. MR 제목의 `[ERD]`와 팀 공지는 [코드 컨벤션 「ERD 변경 공유」](../../03-conventions/code-convention.md#erd-변경-공유)를 따릅니다.

## 운영 수동 적용 절차

운영 RDS는 사람이 승인한 뒤 [`infra/k8s/eks/db-init.sh`](../../../../infra/k8s/eks/db-init.sh)의 `--seed`로 적용합니다. 스크립트는 클러스터 안 임시 pod에서 앱 계정 `gscode_app`으로 SQL을 실행하므로, 객체의 소유자가 기존 테이블과 같습니다. `app` 테이블이 이미 있으면 원본 스키마는 건너뛰고 `--seed` 파일만 실행합니다.

1. 위 목록에서 📅 계획인 버전을 번호 순서대로 고릅니다. 한 번에 한 버전씩 적용합니다.
2. 버전 문서의 up SQL을 파일로 꺼냅니다(저장소 루트에서).

   ```sh
   awk '/^## up/{f=1} f&&/^```sql/{p=1;next} p&&/^```/{exit} p' docs/wiki/02-architecture/db-changes/0002-2026-10-27-ops-objects.md > /tmp/0002-up.sql
   ```

3. 대상과 파일을 확인하고(아무것도 바꾸지 않음), 승인을 받은 뒤 `--yes`로 실행합니다.

   ```sh
   bash infra/k8s/eks/db-init.sh --context <운영 EKS 컨텍스트> --seed /tmp/0002-up.sql
   bash infra/k8s/eks/db-init.sh --context <운영 EKS 컨텍스트> --seed /tmp/0002-up.sql --yes
   ```

4. 버전 문서의 「적용 후 확인」 쿼리로 결과를 확인합니다.
5. 버전 문서와 위 목록의 운영 적용 상태를 「✅ 적용됨(날짜, 적용한 사람, `db-init.sh --seed`)」으로 고치는 MR을 올립니다.

되돌릴 때는 같은 방법으로 down SQL을 꺼내 `--seed`로 실행합니다(`/^## down/`).

## 로컬·개발 DB

- 새로 만드는 DB(루트 `compose.yml`, 모듈별 compose, Testcontainers)는 원본으로 만들어지므로 따로 할 일이 없습니다.
- 이미 있는 로컬 DB에는 새 버전의 up SQL을 직접 실행하거나, `docker compose down -v`로 지우고 다시 만듭니다.

  ```sh
  docker compose exec -T postgres psql -U gscode -d gscode -v ON_ERROR_STOP=1 < /tmp/0002-up.sql
  ```
