# 0001. 마이그레이션 도구 대신 schema.sql로 테이블을 관리한다

- 상태: 일부 대체됨(→ [팀 ADR 0026](../../../../docs/wiki/02-architecture/adr/0026-shared-db-schema-source-and-versioned-changes.md): 스키마 원본은 `common/db/schema.sql` 하나, 앱은 기동할 때 DDL을 실행하지 않음. Flyway를 쓰지 않는 결정은 유지)
- 날짜: 2026-10-16
- 결정자: 팀 OS(Flyway 미사용 합의), 운영 관리 담당(관리 방식 선택)
- 관련: 운영 관리 기능, S15P31A406-23

## 배경

- 팀 코드 컨벤션에는 "스키마 변경은 마이그레이션 도구(Flyway 예정)로만 수행한다"고 되어 있었습니다. 운영 관리 백엔드도 처음에는 Flyway를 넣어 두었습니다.
- 2026-10-16 팀 합의로 **Flyway를 쓰지 않기로 했습니다.** 그래서 테이블을 누가, 언제 만들고 바꾸는지 다시 정해야 했습니다.
- 테이블 설계는 이미 ERD와 DDL로 정해져 있습니다(테이블 9개, 외래키 12개). 컬럼 주석, 고유 인덱스 이름, 외래키 이름까지 들어 있습니다.
- 로컬은 Docker Compose의 PostgreSQL 16, 통합 테스트는 Testcontainers를 씁니다. 두 환경 모두 빈 DB에서 시작합니다.

## 검토한 선택지

1. **Hibernate 자동 생성** (`ddl-auto=update`)
  - 장점: SQL을 관리할 필요가 없습니다. 엔티티만 고치면 됩니다.
  - 단점: DDL의 주석, 인덱스 이름, 외래키 이름이 반영되지 않아 팀 설계와 달라집니다. 컬럼 삭제나 이름 변경을 하지 못하고, 무엇이 바뀌었는지 기록이 남지 않습니다. 운영 DB에서 쓰기에는 위험합니다.
2. **DDL 파일 실행** (`schema.sql` + `ddl-auto=validate`)
  - 장점: 팀이 설계한 DDL 그대로 테이블이 만들어집니다. 빈 DB에서 앱을 켜기만 하면 됩니다. Hibernate는 엔티티와 테이블이 맞는지 검사만 하므로, 엔티티와 스키마가 어긋나면 앱 시작 단계에서 바로 드러납니다.
  - 단점: 앱이 시작할 때마다 실행되므로 SQL을 여러 번 실행해도 안전하게 써야 합니다. 이미 있는 테이블의 컬럼 타입·이름 변경은 자동으로 반영되지 않습니다.
3. **DB에서 직접 관리** (`ddl-auto=none`, DataGrip 등으로 수동 실행)
  - 장점: 앱이 스키마에 전혀 관여하지 않습니다.
  - 단점: 팀원마다, 테스트마다 DB를 손으로 맞춰야 합니다. Testcontainers 통합 테스트에서 테이블이 자동으로 생기지 않습니다.

## 결정

**선택지 2를 채택합니다.** `src/main/resources/schema.sql` + `spring.jpa.hibernate.ddl-auto=validate`로 테이블을 관리합니다.

- 팀이 설계한 DDL을 그대로 쓸 수 있고, 로컬·테스트 환경 모두 빈 DB에서 같은 구조로 시작합니다.
- `validate`가 엔티티와 테이블의 불일치를 앱 시작 시점에 잡아 줍니다. Flyway가 없어도 "코드와 스키마가 맞는지"를 확인하는 장치는 남습니다.
- 설정은 다음과 같습니다.
  - `spring.sql.init.mode=${SQL_INIT_MODE:always}`: 앱 시작 시 `schema.sql` 실행. 끄려면 `SQL_INIT_MODE=never`.
  - `spring.sql.init.encoding=UTF-8`: Windows에서 한국어 주석이 깨지지 않게 합니다.

## 영향

- **`schema.sql`은 여러 번 실행해도 안전하게 씁니다.** 테이블·인덱스는 `IF NOT EXISTS`, 외래키는 `DROP CONSTRAINT IF EXISTS` 후 다시 추가합니다. PostgreSQL이 `ADD CONSTRAINT IF NOT EXISTS`를 지원하지 않기 때문입니다. 자세한 작성 규칙은 [코드 컨벤션 §10](../conventions/code.md#10-db-스키마)에 있습니다.
- **외래키를 매번 다시 만듭니다.** 앱 시작 때마다 참조 무결성을 다시 검사하므로, 규칙을 어긴 데이터가 있으면 앱이 뜨지 않습니다. 데이터가 많아지면 시작이 느려질 수 있습니다.
- **기존 테이블의 구조 변경은 자동으로 되지 않습니다.** 컬럼 타입 변경, 이름 변경, 삭제는 변경 SQL을 MR에 함께 적고 각 DB에 직접 적용합니다. 로컬은 `docker compose down -v`로 DB를 지우고 다시 만들어도 됩니다.
- **운영(RDS) 배포 전에 다시 검토합니다.** 운영 DB에서 시작할 때마다 스크립트를 실행할지, `SQL_INIT_MODE=never`로 끄고 배포 절차에서 적용할지는 배포 설정(S15P31A406-26)을 만들 때 정합니다.
- **문서 동기화**: 스키마를 바꾸면 같은 MR에서 `schema.sql`, [ERD](../erd.md)의 DDL을 함께 갱신합니다.
- **검증**: 통합 테스트(`OpsApplicationTests`)가 테이블 9개·외래키 12개 생성, 한국어 주석, 재실행 안전성을 확인합니다.
- 팀 코드 컨벤션과 팀 위키 ERD의 "Flyway 예정" 문구는 이 결정에 맞춰 "Flyway를 쓰지 않는다"로 고쳤습니다(2026-10-16).
