# ERD

> 상태: **초안** (Notion 「ERD」 페이지의 `ERD_초안_20261015`와 원본 DDL 기준, 2026-10-16 동기화). 확정되면 각 모듈의 DDL 스크립트가 기준이 됩니다(Flyway는 쓰지 않습니다. 운영 관리 백엔드는 [ops ADR-0001](../../../ops/backend/docs/adr/0001-schema-sql-instead-of-flyway.md) 참고).

![ERD 초안 (2026-10-15)](../../assets/architecture/erd-draft-20261015.png)

## 영역

| 영역 | 테이블 |
| --- | --- |
| 회원 | `member`, `notification`, `lifecycle_event` |
| 앱 기반 | `app`, `template`, `data_source`, `app_data_source` |
| 공개·심사 | `publish_request`, `publish_request_data_source` |

## 테이블

표의 `NN`은 NOT NULL입니다. 설명은 원본 DDL의 COMMENT를 옮겼습니다.

### `member` (회원)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `member_id` | BIGINT AUTO_INCREMENT | ✔ | | 회원 ID (PK) |
| `name` | VARCHAR(100) | ✔ | | 이름 |
| `sso_subject` | VARCHAR(255) | ✔ | | SSO 식별자 (UNIQUE) |
| `employee_no` | VARCHAR(50) | ✔ | | 사번 (UNIQUE) |
| `email` | VARCHAR(255) | ✔ | | 이메일(Outlook) |
| `role` | ENUM('DEVELOPER', 'REVIEWER', 'ADMIN') | ✔ | `DEVELOPER` | 역할 |
| `status` | ENUM('ACTIVE', 'INACTIVE') | ✔ | `ACTIVE` | 상태 |
| `created_at` | DATETIME | ✔ | `CURRENT_TIMESTAMP` | 가입일시(최초 로그인) |
| `updated_at` | DATETIME | ✔ | `CURRENT_TIMESTAMP` (수정 시 갱신) | 수정일시 |

### `notification` (플랫폼 내 알림)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `notification_id` | BIGINT AUTO_INCREMENT | ✔ | | 알림 ID (PK) |
| `recipient_id` | BIGINT | ✔ | | 수신 회원 ID (FK → `member`) |
| `title` | VARCHAR(200) | ✔ | | 제목 |
| `content` | TEXT | ✔ | | 내용 |
| `url` | VARCHAR(255) | | | 연결 URL |
| `created_at` | DATETIME | ✔ | | 발송일시 |
| `checked_at` | DATETIME | | | 읽은 일시 |

### `lifecycle_event` (앱 Lifecycle 이벤트)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `lifecycle_event_id` | BIGINT AUTO_INCREMENT | ✔ | | Lifecycle 이벤트 ID (PK) |
| `app_id` | BIGINT | ✔ | | 앱 ID (FK → `app`) |
| `event_type` | VARCHAR(30) | ✔ | | 유형: `INACTIVE_DETECTED` / `OWNER_NOTIFIED` / `ADMIN_NOTIFIED` / `EXTENDED` / `STOPPED` / `ARCHIVED` / `DISPOSED` |
| `actor_id` | BIGINT | | | 수행자 ID, 시스템이면 NULL (FK → `member`) |
| `detail` | VARCHAR(1000) | | | 상세 |
| `respond_until` | DATETIME | | | 응답 기한(알림 후 7일) |
| `created_at` | DATETIME | ✔ | `CURRENT_TIMESTAMP` | 발생일시 |

### `app` (앱, 프로젝트)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `app_id` | BIGINT AUTO_INCREMENT | ✔ | | 앱 ID (PK) |
| `name` | VARCHAR(100) | ✔ | | 앱 이름, 중복 불가 (UNIQUE) |
| `description` | VARCHAR(2000) | | | 설명 |
| `owner_id` | BIGINT | ✔ | | 소유자 회원 ID (FK → `member`) |
| `template_id` | BIGINT | ✔ | | 템플릿 ID (FK → `template`) |
| `status` | ENUM('DEVELOPING', 'REVIEWING', 'OPERATING', 'STOPPED', 'INACTIVE', 'ARCHIVED', 'DISPOSED') | ✔ | `DEVELOPING` | 상태 |
| `gitlab_url` | VARCHAR(255) | | | GitLab 프로젝트. Base URL은 생략하고 조직명과 프로젝트명만 입력합니다. |
| `subdomain` | VARCHAR(63) | ✔ | | 서브도메인 (UNIQUE) |
| `deployed_image_name` | VARCHAR(255) | | | 배포된 이미지 이름과 태그 |
| `last_accessed_at` | DATETIME | | | 마지막 접속일시 |
| `expires_at` | DATETIME | | | 사용 기간 만료일(연장 시 갱신) |
| `created_at` | DATETIME | ✔ | `CURRENT_TIMESTAMP` | 생성일시 |
| `updated_at` | DATETIME | ✔ | `CURRENT_TIMESTAMP` (수정 시 갱신) | 수정일시 |

### `template` (표준 템플릿)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `template_id` | BIGINT AUTO_INCREMENT | ✔ | | 템플릿 ID (PK) |
| `name` | VARCHAR(100) | ✔ | | 템플릿명 (UNIQUE, 인덱스 이름은 `uk_template_name_version`) |
| `description` | VARCHAR(1000) | | | 설명 |
| `gitlab_url` | VARCHAR(500) | ✔ | | 템플릿 저장소 URL |
| `status` | ENUM('ACTIVE', 'DEPRECATED') | ✔ | `ACTIVE` | 상태 |
| `created_at` | DATETIME | ✔ | `CURRENT_TIMESTAMP` | 생성일시 |
| `updated_at` | DATETIME | ✔ | `CURRENT_TIMESTAMP` (수정 시 갱신) | 수정일시 |

### `data_source` (데이터 소스)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `data_source_id` | BIGINT AUTO_INCREMENT | ✔ | | 데이터 소스 ID (PK) |
| `display_name` | VARCHAR(100) | ✔ | | 데이터 소스명 (UNIQUE) |
| `athena_table_name` | VARCHAR(255) | ✔ | | 대상 테이블 이름 (UNIQUE) |
| `description` | VARCHAR(500) | ✔ | | 설명 |

### `app_data_source` (앱 사용 데이터 소스, N:N)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `app_id` | BIGINT | ✔ | | 앱 ID (PK, FK → `app`) |
| `data_source_id` | BIGINT | ✔ | | 데이터 소스 ID (PK, FK → `data_source`) |
| `granted_at` | DATETIME | | | 운영 데이터 접근 권한 부여일시 |

### `publish_request` (공개 요청 심사)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `publish_request_id` | BIGINT AUTO_INCREMENT | ✔ | | 공개 요청 ID (PK) |
| `app_id` | BIGINT | ✔ | | 앱 ID (FK → `app`) |
| `requester_id` | BIGINT | ✔ | | 요청자 ID (FK → `member`) |
| `image_name` | VARCHAR(255) | ✔ | | 대상 도커 이미지 |
| `change_log` | TEXT | ✔ | | 버전 설명 |
| `status` | ENUM('PENDING', 'APPROVED', 'REJECTED', 'CANCELED') | ✔ | `PENDING` | 상태 |
| `reviewer_id` | BIGINT | | | 승인자 ID (FK → `member`) |
| `reviewer_comment` | TEXT | | | 심사 의견 |
| `created_at` | DATETIME | ✔ | `CURRENT_TIMESTAMP` | 요청일시 |
| `closed_at` | DATETIME | | | 심사 결정 일시 |

### `publish_request_data_source` (공개 요청 - 데이터 소스, N:N)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `publish_request_id` | BIGINT | ✔ | | 공개 요청 ID (PK, FK → `publish_request`) |
| `data_source_id` | BIGINT | ✔ | | 사용 데이터 소스 ID (PK, FK → `data_source`) |

## 인덱스와 외래 키

| 종류 | 이름 | 대상 |
| --- | --- | --- |
| UNIQUE | `uk_member_employee_no` | `member(employee_no)` |
| UNIQUE | `uk_member_sso_subject` | `member(sso_subject)` |
| UNIQUE | `uk_app_name` | `app(name)` |
| UNIQUE | `uk_app_subdomain` | `app(subdomain)` |
| UNIQUE | `uk_template_name_version` | `template(name)` |
| UNIQUE | `uk_data_source_name` | `data_source(display_name)` |
| UNIQUE | `ux_data_source_athena_table_name` | `data_source(athena_table_name)` |
| FK | `fk_app_owner` | `app.owner_id` → `member.member_id` |
| FK | `fk_app_template` | `app.template_id` → `template.template_id` |
| FK | `fk_app_ds_app` | `app_data_source.app_id` → `app.app_id` |
| FK | `fk_app_ds_ds` | `app_data_source.data_source_id` → `data_source.data_source_id` |
| FK | `fk_lifecycle_app` | `lifecycle_event.app_id` → `app.app_id` |
| FK | `fk_lifecycle_actor` | `lifecycle_event.actor_id` → `member.member_id` |
| FK | `fk_noti_recipient` | `notification.recipient_id` → `member.member_id` |
| FK | `fk_publish_app` | `publish_request.app_id` → `app.app_id` |
| FK | `fk_publish_requester` | `publish_request.requester_id` → `member.member_id` |
| FK | `fk_publish_request_reviewer_id` | `publish_request.reviewer_id` → `member.member_id` |
| FK | `fk_prds_request` | `publish_request_data_source.publish_request_id` → `publish_request.publish_request_id` |
| FK | `fk_prds_ds` | `publish_request_data_source.data_source_id` → `data_source.data_source_id` |

## 원본 DDL

원본 DDL은 MySQL 문법(`AUTO_INCREMENT`, `ENUM`, `ON UPDATE CURRENT_TIMESTAMP`, `COMMENT`)으로 작성되어 있습니다. MR 리뷰에서 정한 대로 `member` COMMENT의 역할 코드를 enum과 같은 `DEVELOPER/REVIEWER/ADMIN`으로 맞추고 `RETIRED`를 지웠습니다.

<details>
<summary>펼쳐 보기</summary>

```sql
CREATE TABLE IF NOT EXISTS `app` (
  `app_id` BIGINT AUTO_INCREMENT NOT NULL COMMENT '앱 ID',
  `name` VARCHAR(100) NOT NULL COMMENT '앱 이름(중복 불가)',
  `description` VARCHAR(2000) COMMENT '설명',
  `owner_id` BIGINT NOT NULL COMMENT '소유자 회원 ID',
  `template_id` BIGINT NOT NULL COMMENT '템플릿 ID',
  `status` ENUM('DEVELOPING', 'REVIEWING', 'OPERATING', 'STOPPED', 'INACTIVE', 'ARCHIVED', 'DISPOSED') NOT NULL DEFAULT 'DEVELOPING' COMMENT '상태',
  `gitlab_url` VARCHAR(255) COMMENT 'Base URL은 생략하고 조직명, 프로젝트명만 입력한다.',
  `subdomain` VARCHAR(63) NOT NULL COMMENT '서브도메인',
  `deployed_image_name` VARCHAR(255) COMMENT '배포된 이미지 이름과 태그',
  `last_accessed_at` DATETIME COMMENT '마지막 접속일시',
  `expires_at` DATETIME COMMENT '사용 기간 만료일(연장 시 갱신)',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '생성일시',
  `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '수정일시',
  PRIMARY KEY (`app_id`)
) COMMENT='앱(프로젝트)';
CREATE UNIQUE INDEX `uk_app_name` ON `app` (`name`);
CREATE UNIQUE INDEX `uk_app_subdomain` ON `app` (`subdomain`);
CREATE TABLE IF NOT EXISTS `app_data_source` (
  `app_id` BIGINT NOT NULL COMMENT '앱 ID',
  `data_source_id` BIGINT NOT NULL COMMENT '데이터 소스 ID',
  `granted_at` DATETIME COMMENT '운영 데이터 접근 권한 부여일시',
  PRIMARY KEY (`app_id`, `data_source_id`)
) COMMENT='앱 사용 데이터 소스';
CREATE TABLE IF NOT EXISTS `data_source` (
  `data_source_id` BIGINT AUTO_INCREMENT NOT NULL COMMENT '데이터 소스 ID',
  `display_name` VARCHAR(100) NOT NULL COMMENT '데이터 소스명',
  `athena_table_name` VARCHAR(255) NOT NULL COMMENT '대상 테이블 이름',
  `description` VARCHAR(500) NOT NULL COMMENT '설명',
  PRIMARY KEY (`data_source_id`)
) COMMENT='데이터 소스';
CREATE UNIQUE INDEX `uk_data_source_name` ON `data_source` (`display_name`);
CREATE UNIQUE INDEX `ux_data_source_athena_table_name` ON `data_source` (`athena_table_name`);
CREATE TABLE IF NOT EXISTS `lifecycle_event` (
  `lifecycle_event_id` BIGINT AUTO_INCREMENT NOT NULL COMMENT 'Lifecycle 이벤트 ID',
  `app_id` BIGINT NOT NULL COMMENT '앱 ID',
  `event_type` VARCHAR(30) NOT NULL COMMENT '유형(INACTIVE_DETECTED/OWNER_NOTIFIED/ADMIN_NOTIFIED/EXTENDED/STOPPED/ARCHIVED/DISPOSED)',
  `actor_id` BIGINT COMMENT '수행자 ID(시스템이면 NULL)',
  `detail` VARCHAR(1000) COMMENT '상세',
  `respond_until` DATETIME COMMENT '응답 기한(알림 후 7일)',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '발생일시',
  PRIMARY KEY (`lifecycle_event_id`)
) COMMENT='앱 Lifecycle 이벤트';
CREATE TABLE IF NOT EXISTS `member` (
  `member_id` BIGINT AUTO_INCREMENT NOT NULL COMMENT '회원 ID',
  `name` VARCHAR(100) NOT NULL COMMENT '이름',
  `sso_subject` VARCHAR(255) NOT NULL COMMENT 'SSO 식별자',
  `employee_no` VARCHAR(50) NOT NULL COMMENT '사번',
  `email` VARCHAR(255) NOT NULL COMMENT '이메일(Outlook)',
  `role` ENUM('DEVELOPER', 'REVIEWER', 'ADMIN') NOT NULL DEFAULT 'DEVELOPER' COMMENT '역할(DEVELOPER/REVIEWER/ADMIN)',
  `status` ENUM('ACTIVE', 'INACTIVE') NOT NULL DEFAULT 'ACTIVE' COMMENT '상태(ACTIVE/INACTIVE)',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '가입일시(최초 로그인)',
  `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '수정일시',
  PRIMARY KEY (`member_id`)
) COMMENT='회원';
CREATE UNIQUE INDEX `uk_member_employee_no` ON `member` (`employee_no`);
CREATE UNIQUE INDEX `uk_member_sso_subject` ON `member` (`sso_subject`);
CREATE TABLE IF NOT EXISTS `notification` (
  `notification_id` BIGINT AUTO_INCREMENT NOT NULL COMMENT '알림 ID',
  `recipient_id` BIGINT NOT NULL COMMENT '수신 회원 ID',
  `title` VARCHAR(200) NOT NULL COMMENT '제목',
  `content` TEXT NOT NULL COMMENT '내용',
  `url` VARCHAR(255) COMMENT '연결 URL',
  `created_at` DATETIME NOT NULL COMMENT '발송일시',
  `checked_at` DATETIME COMMENT '읽은 일시(플랫폼 내 알림)',
  PRIMARY KEY (`notification_id`)
) COMMENT='알림 (플랫폼 내 알림)';
CREATE TABLE IF NOT EXISTS `publish_request` (
  `publish_request_id` BIGINT AUTO_INCREMENT NOT NULL COMMENT '공개 요청 ID',
  `app_id` BIGINT NOT NULL COMMENT '앱 ID',
  `requester_id` BIGINT NOT NULL COMMENT '요청자 ID',
  `image_name` VARCHAR(255) NOT NULL COMMENT '대상 도커 이미지',
  `change_log` TEXT NOT NULL COMMENT '버전 설명',
  `status` ENUM('PENDING', 'APPROVED', 'REJECTED', 'CANCELED') NOT NULL DEFAULT 'PENDING' COMMENT '상태',
  `reviewer_id` BIGINT COMMENT '승인자 ID',
  `reviewer_comment` TEXT COMMENT '심사 의견',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '요청일시',
  `closed_at` DATETIME COMMENT '심사 결정 일시',
  PRIMARY KEY (`publish_request_id`)
) COMMENT='공개 요청 심사';
CREATE TABLE IF NOT EXISTS `publish_request_data_source` (
  `publish_request_id` BIGINT NOT NULL COMMENT '공개 요청 ID',
  `data_source_id` BIGINT NOT NULL COMMENT '사용 데이터 소스 ID',
  PRIMARY KEY (`publish_request_id`, `data_source_id`)
) COMMENT='공개 요청 심사 - 데이터 소스 (매핑 테이블)';
CREATE TABLE IF NOT EXISTS `template` (
  `template_id` BIGINT AUTO_INCREMENT NOT NULL COMMENT '템플릿 ID',
  `name` VARCHAR(100) NOT NULL COMMENT '템플릿명',
  `description` VARCHAR(1000) COMMENT '설명',
  `gitlab_url` VARCHAR(500) NOT NULL COMMENT '템플릿 저장소 URL',
  `status` ENUM('ACTIVE', 'DEPRECATED') NOT NULL DEFAULT 'ACTIVE' COMMENT '상태',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '생성일시',
  `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '수정일시',
  PRIMARY KEY (`template_id`)
) COMMENT='표준 템플릿';
CREATE UNIQUE INDEX `uk_template_name_version` ON `template` (`name`);
ALTER TABLE `app` ADD CONSTRAINT `fk_app_owner` FOREIGN KEY (`owner_id`) REFERENCES `member` (`member_id`);
ALTER TABLE `app` ADD CONSTRAINT `fk_app_template` FOREIGN KEY (`template_id`) REFERENCES `template` (`template_id`);
ALTER TABLE `app_data_source` ADD CONSTRAINT `fk_app_ds_app` FOREIGN KEY (`app_id`) REFERENCES `app` (`app_id`);
ALTER TABLE `app_data_source` ADD CONSTRAINT `fk_app_ds_ds` FOREIGN KEY (`data_source_id`) REFERENCES `data_source` (`data_source_id`);
ALTER TABLE `lifecycle_event` ADD CONSTRAINT `fk_lifecycle_actor` FOREIGN KEY (`actor_id`) REFERENCES `member` (`member_id`);
ALTER TABLE `lifecycle_event` ADD CONSTRAINT `fk_lifecycle_app` FOREIGN KEY (`app_id`) REFERENCES `app` (`app_id`);
ALTER TABLE `notification` ADD CONSTRAINT `fk_noti_recipient` FOREIGN KEY (`recipient_id`) REFERENCES `member` (`member_id`);
ALTER TABLE `publish_request` ADD CONSTRAINT `fk_publish_app` FOREIGN KEY (`app_id`) REFERENCES `app` (`app_id`);
ALTER TABLE `publish_request` ADD CONSTRAINT `fk_publish_request_reviewer_id` FOREIGN KEY (`reviewer_id`) REFERENCES `member` (`member_id`);
ALTER TABLE `publish_request` ADD CONSTRAINT `fk_publish_requester` FOREIGN KEY (`requester_id`) REFERENCES `member` (`member_id`);
ALTER TABLE `publish_request_data_source` ADD CONSTRAINT `fk_prds_ds` FOREIGN KEY (`data_source_id`) REFERENCES `data_source` (`data_source_id`);
ALTER TABLE `publish_request_data_source` ADD CONSTRAINT `fk_prds_request` FOREIGN KEY (`publish_request_id`) REFERENCES `publish_request` (`publish_request_id`);
```

</details>
