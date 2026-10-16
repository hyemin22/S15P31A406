# ERD

> 상태: **초안** (Notion 「ERD」 페이지의 `ERD_초안_20261015`, 2026-10-16 동기화). 확정되면 마이그레이션(Flyway 예정) 스크립트가 기준이 됩니다.

![ERD 초안 (2026-10-15)](../../assets/architecture/erd-draft-20261015.png)

## 영역과 테이블

이미지에서 읽은 내용입니다. `…`은 원본 이미지에서 잘려 보이지 않는 값입니다.

### 회원

| 테이블 | 컬럼 |
| --- | --- |
| `member` (회원) | `member_id` PK, `name`, `sso_subject`(SSO 식별자), `employee_no`(사번), `email`, `role` ENUM('DEVELOPER', 'REVIEWER', …), `status` ENUM('ACTIVE', 'INACTIVE'), `created_at`, `updated_at` |
| `notification` (플랫폼 내 알림) | `notification_id` PK, `recipient_id`(수신 회원), `title`, `content`, `url`(연결 URL), `created_at`(발송일시), `checked_at`(읽은 일시) |
| `lifecycle_event` (앱 Lifecycle 이벤트) | `lifecycle_event_id` PK, `app_id`, `event_type`, `actor_id`(수행자, 시스템이면 NULL), `detail`, `respond_until`(응답 기한, 알림 후 7일), `created_at` |

### 앱 기반

| 테이블 | 컬럼 |
| --- | --- |
| `app` (앱) | `app_id` PK, `name`, `description`, `owner_id`(소유 회원), `template_id`, `status` ENUM('DEVELOPING', 'REVIEWING', …), `gitlab_url`(GitLab 프로젝트), `subdomain`, `deployed_image_name`(배포된 이미지 이름과 태그), `last_accessed_at`(마지막 접속일시), `expires_at`(사용 기간 만료일, 연장 시 갱신), `created_at`, `updated_at` |
| `template` (표준 템플릿) | `template_id` PK, `name`, `description`, `gitlab_url`(템플릿 저장소 URL), `status` ENUM('ACTIVE', 'DEPRECATED'), `created_at`, `updated_at` |
| `data_source` (데이터 소스) | `data_source_id` PK, `display_name`, `athena_table_name`, `description` |
| `app_data_source` (앱 - 데이터 소스, N:N) | `app_id`, `data_source_id`, `granted_at`(운영 데이터 접근 권한 부여일시) |

### 공개·심사

| 테이블 | 컬럼 |
| --- | --- |
| `publish_request` (공개 요청 심사) | `publish_request_id` PK, `app_id`, `requester_id`, `image_name`(대상 도커 이미지), `change_log`(버전 설명), `status` ENUM('PENDING', 'APPROVED', 'REJE…'), `reviewer_id`(승인자), `reviewer_comment`(심사 의견), `created_at`(요청일시), `closed_at`(심사 결정 일시) |
| `publish_request_data_source` (공개 요청 - 데이터 소스, N:N) | `publish_request_id`, `data_source_id` |

## 관계

- 회원 1 : N 알림, 회원 1 : N 앱(소유자), 회원 1 : N 공개 요청(요청자)
- 앱 1 : N Lifecycle 이벤트, 앱 1 : N 공개 요청
- 표준 템플릿 1 : N 앱
- 앱 N : N 데이터 소스(`app_data_source`), 공개 요청 N : N 데이터 소스(`publish_request_data_source`)
