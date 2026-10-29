package kr.co.gscode.deployment.appdb.guard

import kr.co.gscode.deployment.appdb.AppDbNames
import java.sql.Connection

/**
 * 앱 DB 크기 한도(ADR 0035 13절)입니다.
 *
 * - DB를 만들 때 DB 제공 계정이 스키마 `gscode_guard`와 확인 함수를 만듭니다([installStatements]). 둘 다 DB 제공 계정 소유라 앱 관리 계정도 바꿀 수 없고,
 *   한도는 세션 설정이 아니라 함수 안에 숫자로 둡니다.
 * - 마이그레이션 Job의 본 컨테이너(`size-guard`, [SizeGuardMain])가 Flyway 뒤에 `public`의 모든 테이블에 문장 단위 트리거를 다시 붙입니다([reattach]).
 * - 한도를 넘은 쓰기는 SQLSTATE [SIZE_LIMIT_SQLSTATE]로 실패하고 롤백됩니다. SQL 콘솔은 이를 ERR-ADB-02로 바꿉니다.
 */
object SizeGuard {
    const val SCHEMA = "gscode_guard"
    const val FUNCTION = "$SCHEMA.check_size()"
    const val TRIGGER = "gscode_size_guard"

    /** 크기 한도를 넘은 쓰기의 SQLSTATE입니다. 템플릿은 「저장 공간이 가득 찼습니다」로 보여 줍니다. */
    const val SIZE_LIMIT_SQLSTATE = "GS001"

    /** 쓰기 잠금 중 저장의 SQLSTATE(권한 없음)입니다. 템플릿은 「잠시 뒤 다시 시도해 주세요」로 보여 줍니다. */
    const val WRITE_LOCKED_SQLSTATE = "42501"

    /** DB 제공 계정이 새 앱 DB에 접속해 실행합니다. 다시 실행해도 같은 결과입니다. */
    fun installStatements(
        limitBytes: Long,
        adminRole: String,
    ): List<String> {
        require(limitBytes > 0) { "앱 DB 크기 한도는 양수여야 합니다." }
        val admin = AppDbNames.quote(adminRole)
        return listOf(
            "CREATE SCHEMA IF NOT EXISTS $SCHEMA",
            "REVOKE ALL ON SCHEMA $SCHEMA FROM PUBLIC",
            "GRANT USAGE ON SCHEMA $SCHEMA TO $admin",
            """
            CREATE OR REPLACE FUNCTION $FUNCTION RETURNS trigger LANGUAGE plpgsql AS ${'$'}${'$'}
            BEGIN
              IF pg_database_size(current_database()) > $limitBytes THEN
                RAISE EXCEPTION 'app database size limit exceeded (%MB)', ${limitBytes / BYTES_PER_MB} USING ERRCODE = '$SIZE_LIMIT_SQLSTATE';
              END IF;
              RETURN NULL;
            END ${'$'}${'$'}
            """.trimIndent(),
            "REVOKE ALL ON FUNCTION $FUNCTION FROM PUBLIC",
            // 트리거를 붙일 때만 확인합니다. 트리거가 돌 때는 권한을 보지 않으므로 제한 계정에는 주지 않습니다.
            "GRANT EXECUTE ON FUNCTION $FUNCTION TO $admin",
        )
    }

    /**
     * 스키마 `public`의 모든 테이블(일반·파티션 부모·파티션, `flyway_schema_history` 포함)에 트리거를 다시 붙이고 붙인 수를 돌려줍니다.
     * 한 트랜잭션이라 하나라도 실패하면 아무것도 바뀌지 않고, 호출한 쪽(Job)이 실패로 끝납니다. 접속 계정은 테이블 소유자(관리 계정)여야 합니다.
     */
    fun reattach(connection: Connection): Int {
        val autoCommit = connection.autoCommit
        connection.autoCommit = false
        try {
            val tables =
                connection
                    .prepareStatement(
                        """
                        SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                        WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p') ORDER BY c.relname
                        """.trimIndent(),
                    ).use { statement ->
                        statement.executeQuery().use { rs -> generateSequence { if (rs.next()) rs.getString(1) else null }.toList() }
                    }
            connection.createStatement().use { statement ->
                tables.forEach { table ->
                    statement.execute(
                        "CREATE OR REPLACE TRIGGER $TRIGGER AFTER INSERT OR UPDATE ON public.${AppDbNames.quote(table)} " +
                            "FOR EACH STATEMENT EXECUTE FUNCTION $FUNCTION",
                    )
                }
            }
            connection.commit()
            return tables.size
        } catch (e: Exception) {
            connection.rollback()
            throw e
        } finally {
            connection.autoCommit = autoCommit
        }
    }

    private const val BYTES_PER_MB = 1024 * 1024
}
