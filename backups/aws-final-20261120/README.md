# 운영 AWS 최종 백업 (2026-11-20)

프로젝트를 마무리하며 운영 AWS 자원을 정리하기 전에, 다시 만들 수 없는 데이터를 받아 둔 것입니다(S15P31A406-614).
다시 빌드할 수 있는 산출물과 유가 데이터는 넣지 않았습니다. 이 폴더는 보관용이며 앱·CI·배포에서 읽지 않습니다.

- 백업 시각: 2026-11-20 03:48 KST (2026-11-19 18:48 UTC)
- 원본: 계정 794726756392, us-east-2. RDS 인스턴스 `gscode`(PostgreSQL 16.13, db.t4g.small), S3 `gscode-guides-794726756392`, SSM Parameter Store
- 방법: 운영 EKS에 임시 Pod(`postgres:16-alpine`, pg_dump 16.16)를 띄워 마스터 계정으로 덤프한 뒤 내려받았습니다. 임시 Pod·Secret·네임스페이스는 지웠습니다.
- 개인정보: 플랫폼 DB의 회원·문의·알림 등에는 프로젝트 팀원들의 이름·이메일·Entra ID가 들어 있습니다. 모두 프로젝트 참가 팀원이라 가리지 않고 그대로 두었습니다(팀 결정).
- 비밀값: 덤프에 비밀번호·토큰·웹훅 주소가 없음을 확인했습니다(gitleaks 8.30.1 검사, 컬럼 이름 검사). 역할 비밀번호는 `--no-role-passwords`로 빼고 받았습니다.

## 들어 있는 것

| 경로 | 내용 |
| --- | --- |
| `rds/globals.sql` | 역할과 역할 멤버십 (`pg_dumpall --globals-only --no-role-passwords`) |
| `rds/gscode.sql` | 플랫폼 DB: 인증·배포 플랫폼·운영 관리 공용 테이블 24개, pgvector RAG 청크 포함 |
| `rds/gscode_data.sql` | 공용 데이터 DB(ADR 0041): 정유 예시 테이블 3개. 지어낸 값입니다 |
| `rds/gscode_data_sample.sql` | 개발용 샘플 데이터 DB(ADR 0056): 같은 형식의 테이블 3개 |
| `rds/app_22_4.sql` 외 3개 | 앱 전용 DB(ADR 0035): `app_<앱 ID>_<번호>` |
| `rds/rowcounts.tsv` | 덤프 시점 운영 DB의 테이블별 정확한 행 수 (DB, 테이블, 행 수) |
| `rds/SHA256SUMS` | 위 파일들의 체크섬 (Pod 안에서 만든 값과 내려받은 값이 같음을 확인) |
| `s3/gscode-guides/inquiries/` | 문의 첨부 1개. 경로가 `inquiry_attachment.storage_key`와 같고, 원래 파일 이름·형식은 그 행에 있습니다 |
| `s3/gscode-guides/thumbnails/` | 앱 대표 이미지 12개. `thumbnails/<앱 ID>/...` |
| `s3/SHA256SUMS` | S3 파일 체크섬 |
| `ssm-parameters.tsv` | SSM 파라미터 40개의 이름과 형식. 값은 넣지 않았습니다 |

`.sql`은 `pg_dump --format=plain --create`라 파일 하나가 DB 하나를 만들고 채웁니다. 버킷의 현재 버전만 받았고 이전 버전은 받지 않았습니다.

## 넣지 않은 것

| 자원 | 이유 |
| --- | --- |
| ECR 이미지 17개 저장소, S3 `gscode-static`(정적 앱 산출물), `gscode-launcher`(설치기) | 저장소·앱 저장소에서 다시 빌드할 수 있음 |
| S3 `gscode-data`, `gscode-sample-data`, Glue `gscode_data`·`gscode_data_sample` | 유가 데이터 (팀 결정으로 제외) |
| S3 `gscode-athena-results` | Athena 결과 캐시 |
| S3 `gscode-guides`의 `rules/`, `policies/`, `current.json` | `development-guardrail/policies/`에서 CI가 올린 것 |
| S3 `gscode-ops`의 `backup/manual/db-change-0013/` | 10-30 member 테이블 일부 덤프. `rds/gscode.sql`에 최신 상태가 있음 |
| S3 `gscode-tfstate`, SSM 값 | 비밀값(RDS 마스터 비밀번호, JWT 개인키 등)이 평문으로 들어 있음. 자원을 정리하면 쓸 곳이 없음 |
| `rdsadmin`, `postgres` DB | RDS 관리용과 빈 DB |

## 복원 방법

로컬에서는 RAG 테이블 때문에 pgvector가 있는 PostgreSQL 16이 필요합니다. 저장소 루트 `compose.yml`과 같은 이미지를 씁니다.

```bash
docker run -d --rm --name gscode-restore -e POSTGRES_PASSWORD=restore \
  -v "$PWD/backups/aws-final-20261120/rds:/dump:ro" pgvector/pgvector:0.8.1-pg16

# 1) 역할: 멤버십의 GRANTED BY는 RDS 관리 역할 이름이라 로컬에서 거부되므로 빼고 다시 부여합니다.
docker exec gscode-restore sh -c 'psql -U postgres -q -f /dump/globals.sql; \
  grep -E "^GRANT " /dump/globals.sql | sed -E "s/ GRANTED BY [^;]+;/;/" | psql -U postgres -q'

# 2) DB: 파일마다 CREATE DATABASE를 포함합니다.
for d in gscode gscode_data gscode_data_sample app_22_4 app_26_9 app_28_17 app_29_15; do
  docker exec gscode-restore psql -U postgres -q -d postgres -f /dump/$d.sql
done
```

1단계에서는 RDS 전용 역할 속성(`rds_temp_tablespace`, `GRANTED BY rdsadmin` 등)에 대한 오류가 나옵니다. 데이터와는 관계없습니다.
2단계는 오류 없이 끝나야 합니다.

## 복원 확인 결과 (2026-11-20)

위 방법으로 `pgvector/pgvector:0.8.1-pg16` 컨테이너에 복원했습니다.

- DB 7개 모두 오류 없음. 확장 `vector` 0.8.1, `pg_stat_statements` 1.10
- 테이블 39개의 행 수가 `rds/rowcounts.tsv`(운영 값)와 모두 같음
- 역할: `GRANTED BY`를 뺀 멤버십 재부여에서 남은 오류는 `rds_temp_tablespace` 1건뿐

주요 행 수: `access_collection_sample` 15,115, `notification` 265, `app_daily_access` 197, `lifecycle_event` 56, `rag_chunk` 48, `publish_request` 34, `app` 29, `member` 7, `inquiry` 7.
