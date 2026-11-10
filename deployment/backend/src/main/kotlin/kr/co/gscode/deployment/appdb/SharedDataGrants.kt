package kr.co.gscode.deployment.appdb

import kr.co.gscode.deployment.appdb.AppDbNames.quote
import org.slf4j.LoggerFactory
import java.sql.Connection

/**
 * 공용 데이터 DB(회사 데이터, [ADR 0041](docs/wiki/02-architecture/adr/0041-shared-data-database.md))에서 앱의 공개 제한 계정
 * `app-<앱 ID>.prod-rw`가 읽을 수 있는 테이블을 원하는 모양으로 맞춥니다. 공용 데이터 DB는 읽기 전용이라 `SELECT`만 주고,
 * 확인용 계정(`dev-*`)에는 주지 않습니다.
 *
 * 개발용 샘플 DB([ADR 0056](docs/wiki/02-architecture/adr/0056-dev-sample-datasets.md))도 같은 방식으로 맞춥니다. 그때는 [env]가
 * [AppDbEnv.DEV]이고 확인용 계정 `app-<앱 ID>.dev-rw`에 줍니다. 한 인스턴스는 한 DB·한 계정만 다룹니다.
 *
 * - DB 제공 계정으로 그 DB에 접속해 실행합니다. 테이블은 공용 데이터 소유 역할이 만들고, DB 제공 계정은 기본 권한으로
 *   `SELECT`만 `WITH GRANT OPTION`으로 받아 앱 역할에 나눠 줍니다(스키마 `public`만). 쓰기 권한은 줄 수도 없습니다.
 * - 읽을 테이블이 하나라도 있으면 DB `CONNECT`와 스키마 `USAGE`를 주고, 없으면 거둡니다. `SELECT`가 아닌 권한이 남아 있으면 거둡니다.
 * - 없는 테이블은 건너뜁니다(관리자가 지웠거나 이름을 바꿈). 다시 불러도 같은 결과입니다.
 */
class SharedDataGrants(
    private val connector: AppDbConnector,
    private val provisioner: String,
    val database: String,
    val env: AppDbEnv = AppDbEnv.PROD,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val accountRole = Regex("^app-([1-9][0-9]*)\\.${Regex.escape(AppDbNames.serviceAccount(env, AppDbAccount.RW))}$")

    /** 이 DB에서 권한을 받는 앱 계정입니다(`app-<앱 ID>.<env>-rw`). */
    fun roleOf(appId: Long): String = AppDbNames.role(appId, env, AppDbAccount.RW)

    /** 스키마 `public`에 그 이름의 테이블(뷰 포함)이 있는지입니다. 데이터 소스 등록·수정에서 봅니다. */
    fun tableExists(table: String): Boolean = withConnection { it.relations().contains(table) }

    /** 테이블(뷰 포함)의 열 이름과 타입입니다(순서대로). 없는 테이블이면 null입니다. 샘플 내려받기(DS-06)에서 씁니다. */
    fun columns(table: String): List<Pair<String, String>>? =
        withConnection { connection ->
            if (table !in connection.relations()) return@withConnection null
            connection
                .prepareStatement(
                    """
                    SELECT a.attname, format_type(a.atttypid, a.atttypmod)
                      FROM pg_attribute a
                     WHERE a.attrelid = (SELECT c.oid FROM pg_class c WHERE c.relnamespace = 'public'::regnamespace AND c.relname = ?)
                       AND a.attnum > 0 AND NOT a.attisdropped
                     ORDER BY a.attnum
                    """.trimIndent(),
                ).use {
                    it.setString(1, table)
                    it.executeQuery().use { rs ->
                        generateSequence { if (rs.next()) rs.getString(1) to rs.getString(2) else null }.toList()
                    }
                }
        }

    /**
     * 테이블의 앞 [limit]행을 읽어 한 행씩 [consumer]에 넘깁니다(값은 문자열, 빈 칸은 null). 읽기 전용 트랜잭션에서 읽고,
     * 없는 테이블이면 false입니다. 샘플 내려받기(DS-06)의 미리보기와 CSV 내보내기에서 씁니다.
     */
    fun readRows(
        table: String,
        limit: Int,
        consumer: (List<String?>) -> Unit,
    ): Boolean =
        withConnection { connection ->
            if (table !in connection.relations()) return@withConnection false
            connection.autoCommit = false
            try {
                connection.createStatement().use { it.execute("SET TRANSACTION READ ONLY") }
                connection.prepareStatement("SELECT * FROM public.${quote(table)} LIMIT ?").use { statement ->
                    statement.fetchSize = 500
                    statement.setInt(1, limit)
                    statement.executeQuery().use { rs ->
                        val count = rs.metaData.columnCount
                        while (rs.next()) consumer((1..count).map { rs.getString(it) })
                    }
                }
            } finally {
                connection.rollback()
            }
            true
        }

    /**
     * 앱의 계정이 읽을 수 있는 테이블을 [tables]로 맞춥니다. 역할이 없으면 줄 수 없으므로 [tables]가 있으면 예외입니다.
     * 바꾼 문장 수를 돌려줍니다.
     */
    fun sync(
        appId: Long,
        tables: Set<String>,
    ): Int {
        val role = roleOf(appId)
        return withConnection { connection ->
            connection.transaction {
                connection.lockApp(appId)
                if (!connection.roleExists(role)) {
                    check(tables.isEmpty()) { "앱 역할이 없어 공용 데이터 권한을 줄 수 없습니다: $role" }
                    return@transaction 0
                }
                apply(connection, role, tables)
            }
        }
    }

    /** 앱 역할의 공용 데이터 권한을 모두 거둡니다. 역할을 지우기(폐기·중단 삭제) 전에 부릅니다. */
    fun revokeAll(appId: Long): Int = sync(appId, emptySet())

    /** 이 DB에 [env] 계정 권한이 남아 있는 앱 ID입니다. 정리할 때 원하는 권한이 없어진 앱을 찾는 데 씁니다. */
    fun grantedAppIds(): Set<Long> =
        withConnection { connection ->
            connection
                .prepareStatement(
                    """
                    SELECT r.rolname FROM pg_class c CROSS JOIN LATERAL aclexplode(c.relacl) a JOIN pg_roles r ON r.oid = a.grantee
                     WHERE c.relnamespace = 'public'::regnamespace
                    UNION
                    SELECT r.rolname FROM pg_database d CROSS JOIN LATERAL aclexplode(d.datacl) a JOIN pg_roles r ON r.oid = a.grantee
                     WHERE d.datname = current_database()
                    """.trimIndent(),
                ).use { statement ->
                    statement.executeQuery().use { rs ->
                        generateSequence { if (rs.next()) rs.getString(1) else null }
                            .mapNotNull {
                                accountRole
                                    .matchEntire(it)
                                    ?.groupValues
                                    ?.get(1)
                                    ?.toLongOrNull()
                            }.toSet()
                    }
                }
        }

    private fun apply(
        connection: Connection,
        role: String,
        tables: Set<String>,
    ): Int {
        val existing = connection.relations()
        tables.filter { it !in existing }.forEach {
            log.warn("공용 데이터 DB에 없는 테이블이라 권한을 주지 않습니다. database={} table={} role={}", database, it, role)
        }
        val wanted = tables.filter { it in existing }.toSet()
        val current = connection.privileges(role)

        var statements = 0
        (wanted + current.keys).sorted().forEach { name ->
            val want = if (name in wanted) setOf(SELECT) else emptySet()
            val have = current[name].orEmpty()
            val target = "public.${quote(name)}"
            if ((want - have).isNotEmpty()) {
                connection.execute("GRANT $SELECT ON TABLE $target TO ${quote(role)}")
                statements++
            }
            (have - want).takeIf { it.isNotEmpty() }?.let {
                connection.execute("REVOKE ${it.sorted().joinToString(", ")} ON TABLE $target FROM ${quote(role)}")
                statements++
            }
        }
        if (wanted.isNotEmpty()) {
            connection.execute("GRANT CONNECT ON DATABASE ${quote(database)} TO ${quote(role)}")
            connection.execute("GRANT USAGE ON SCHEMA public TO ${quote(role)}")
        } else {
            connection.execute("REVOKE USAGE ON SCHEMA public FROM ${quote(role)}")
            connection.execute("REVOKE CONNECT ON DATABASE ${quote(database)} FROM ${quote(role)}")
        }
        log.info("공용 데이터 권한을 맞췄습니다. database={} role={} tables={} changed={}", database, role, wanted.sorted(), statements)
        return statements
    }

    private fun <T> withConnection(block: (Connection) -> T): T = connector.withConnection(database, provisioner, block)

    companion object {
        /** `pg_advisory_xact_lock(클래스, 앱 ID)`의 클래스 값("SDGR")입니다. 같은 앱의 권한 맞추기를 하나씩 합니다. */
        private const val LOCK_CLASS = 0x53444752
        private const val SELECT = "SELECT"

        /** 테이블·분할 테이블·뷰·구체화 뷰·외부 테이블입니다. */
        private val RELATION_KINDS = arrayOf("r", "p", "v", "m", "f")

        /** 공용 데이터 DB(회사 데이터)에서 권한을 받는 공개 제한 계정입니다. */
        fun role(appId: Long): String = AppDbNames.role(appId, AppDbEnv.PROD, AppDbAccount.RW)

        private fun Connection.lockApp(appId: Long) {
            prepareStatement("SELECT pg_advisory_xact_lock(?, ?)").use {
                it.setInt(1, LOCK_CLASS)
                it.setInt(2, Math.toIntExact(appId))
                it.execute()
            }
        }

        private fun Connection.relations(): Set<String> =
            prepareStatement("SELECT relname FROM pg_class WHERE relnamespace = 'public'::regnamespace AND relkind::text = ANY (?)").use {
                it.setArray(1, createArrayOf("text", RELATION_KINDS))
                it.executeQuery().use { rs -> generateSequence { if (rs.next()) rs.getString(1) else null }.toSet() }
            }

        /** 스키마 `public`의 테이블에서 [role]이 직접 받은 권한입니다(이름 → 권한 종류). */
        private fun Connection.privileges(role: String): Map<String, Set<String>> =
            prepareStatement(
                """
                SELECT c.relname, a.privilege_type
                  FROM pg_class c CROSS JOIN LATERAL aclexplode(c.relacl) a
                 WHERE c.relnamespace = 'public'::regnamespace AND c.relkind::text = ANY (?)
                   AND a.grantee = (SELECT oid FROM pg_roles WHERE rolname = ?)
                """.trimIndent(),
            ).use {
                it.setArray(1, createArrayOf("text", RELATION_KINDS))
                it.setString(2, role)
                it.executeQuery().use { rs ->
                    val result = mutableMapOf<String, MutableSet<String>>()
                    while (rs.next()) result.getOrPut(rs.getString(1)) { mutableSetOf() }.add(rs.getString(2))
                    result
                }
            }
    }
}
