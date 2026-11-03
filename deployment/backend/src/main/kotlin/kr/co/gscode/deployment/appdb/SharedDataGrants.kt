package kr.co.gscode.deployment.appdb

import kr.co.gscode.deployment.appdb.AppDbNames.quote
import org.slf4j.LoggerFactory
import java.sql.Connection

/** 공용 데이터 DB 테이블에 주는 권한입니다. 데이터 소스 세부 권한(읽기·생성·수정·삭제)과 하나씩 맞습니다. */
enum class SharedTablePrivilege { SELECT, INSERT, UPDATE, DELETE }

/**
 * 공용 데이터 DB(회사 데이터, [ADR 0040](docs/wiki/02-architecture/adr/0040-shared-data-database.md))에서 앱의 공개 제한 계정
 * `app-<앱 ID>.prod-rw`가 가진 권한을 원하는 모양으로 맞춥니다. 확인용 계정(`dev-*`)에는 주지 않습니다.
 *
 * - DB 제공 계정으로 그 DB에 접속해 실행합니다. 테이블은 공용 데이터 소유 역할이 만들고, DB 제공 계정은 기본 권한으로
 *   `SELECT`·`INSERT`·`UPDATE`·`DELETE`를 `WITH GRANT OPTION`으로 받아 앱 역할에 나눠 줍니다(스키마 `public`만).
 * - 원하는 권한이 하나라도 있으면 DB `CONNECT`와 스키마 `USAGE`를 주고, 없으면 거둡니다.
 *   `INSERT`를 주는 테이블의 시퀀스(`serial`·identity)에는 `USAGE`를 함께 줍니다.
 * - 없는 테이블은 건너뜁니다(관리자가 지웠거나 이름을 바꿈). 다시 불러도 같은 결과입니다.
 */
class SharedDataGrants(
    private val connector: AppDbConnector,
    private val provisioner: String,
    val database: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 스키마 `public`에 그 이름의 테이블(뷰 포함)이 있는지입니다. 데이터 소스 등록·수정에서 봅니다. */
    fun tableExists(table: String): Boolean = withConnection { it.relations(RELATION_KINDS).contains(table) }

    /**
     * 앱의 공개 제한 계정 권한을 [desired](테이블 이름 → 권한)로 맞춥니다. 역할이 없으면 줄 수 없으므로 [desired]가 있으면 예외입니다.
     * 바꾼 문장 수를 돌려줍니다.
     */
    fun sync(
        appId: Long,
        desired: Map<String, Set<SharedTablePrivilege>>,
    ): Int {
        val role = role(appId)
        return withConnection { connection ->
            connection.transaction {
                connection.lockApp(appId)
                if (!connection.roleExists(role)) {
                    check(desired.isEmpty()) { "앱 역할이 없어 공용 데이터 권한을 줄 수 없습니다: $role" }
                    return@transaction 0
                }
                apply(connection, role, desired)
            }
        }
    }

    /** 앱 역할의 공용 데이터 권한을 모두 거둡니다. 역할을 지우기(폐기·중단 삭제) 전에 부릅니다. */
    fun revokeAll(appId: Long): Int = sync(appId, emptyMap())

    /** 공용 데이터 DB에 권한이 남아 있는 앱 ID입니다. 정리할 때 원하는 권한이 없어진 앱을 찾는 데 씁니다. */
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
                                PROD_RW_ROLE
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
        desired: Map<String, Set<SharedTablePrivilege>>,
    ): Int {
        val tables = connection.relations(RELATION_KINDS)
        desired.keys.filter { it !in tables }.forEach {
            log.warn("공용 데이터 DB에 없는 테이블이라 권한을 주지 않습니다. database={} table={} role={}", database, it, role)
        }
        val wanted = desired.filterKeys { it in tables }.mapValues { (_, privileges) -> privileges.map { it.name }.toSet() }
        val sequences = connection.ownedSequences()
        val wantedSequences =
            wanted
                .filterValues { SharedTablePrivilege.INSERT.name in it }
                .keys
                .flatMap { sequences[it].orEmpty() }
                .associateWith { setOf(SEQUENCE_USAGE) }

        var statements = 0
        statements += connection.reconcile("TABLE", role, wanted, connection.privileges(role, RELATION_KINDS))
        statements += connection.reconcile("SEQUENCE", role, wantedSequences, connection.privileges(role, SEQUENCE_KINDS))
        if (wanted.values.any { it.isNotEmpty() }) {
            connection.execute("GRANT CONNECT ON DATABASE ${quote(database)} TO ${quote(role)}")
            connection.execute("GRANT USAGE ON SCHEMA public TO ${quote(role)}")
        } else {
            connection.execute("REVOKE USAGE ON SCHEMA public FROM ${quote(role)}")
            connection.execute("REVOKE CONNECT ON DATABASE ${quote(database)} FROM ${quote(role)}")
        }
        log.info("공용 데이터 권한을 맞췄습니다. database={} role={} tables={} changed={}", database, role, wanted.keys.sorted(), statements)
        return statements
    }

    /** 원하는 권한([wanted])과 지금 권한([current])의 차이만 `GRANT`·`REVOKE`합니다. */
    private fun Connection.reconcile(
        kind: String,
        role: String,
        wanted: Map<String, Set<String>>,
        current: Map<String, Set<String>>,
    ): Int {
        var statements = 0
        (wanted.keys + current.keys).sorted().forEach { name ->
            val want = wanted[name].orEmpty()
            val have = current[name].orEmpty()
            val target = "$kind public.${quote(name)}"
            (want - have).takeIf { it.isNotEmpty() }?.let {
                execute("GRANT ${it.sorted().joinToString(", ")} ON $target TO ${quote(role)}")
                statements++
            }
            (have - want).takeIf { it.isNotEmpty() }?.let {
                execute("REVOKE ${it.sorted().joinToString(", ")} ON $target FROM ${quote(role)}")
                statements++
            }
        }
        return statements
    }

    private fun <T> withConnection(block: (Connection) -> T): T = connector.withConnection(database, provisioner, block)

    companion object {
        /** `pg_advisory_xact_lock(클래스, 앱 ID)`의 클래스 값("SDGR")입니다. 같은 앱의 권한 맞추기를 하나씩 합니다. */
        private const val LOCK_CLASS = 0x53444752
        private const val SEQUENCE_USAGE = "USAGE"

        /** 테이블·분할 테이블·뷰·구체화 뷰·외부 테이블입니다. */
        private val RELATION_KINDS = listOf("r", "p", "v", "m", "f")
        private val SEQUENCE_KINDS = listOf("S")
        private val PROD_RW_ROLE = Regex("^app-([1-9][0-9]*)\\.prod-rw$")

        fun role(appId: Long): String = AppDbNames.role(appId, AppDbEnv.PROD, AppDbAccount.RW)

        private fun Connection.lockApp(appId: Long) {
            prepareStatement("SELECT pg_advisory_xact_lock(?, ?)").use {
                it.setInt(1, LOCK_CLASS)
                it.setInt(2, Math.toIntExact(appId))
                it.execute()
            }
        }

        private fun Connection.relations(kinds: List<String>): Set<String> =
            prepareStatement("SELECT relname FROM pg_class WHERE relnamespace = 'public'::regnamespace AND relkind::text = ANY (?)").use {
                it.setArray(1, createArrayOf("text", kinds.toTypedArray()))
                it.executeQuery().use { rs -> generateSequence { if (rs.next()) rs.getString(1) else null }.toSet() }
            }

        /** 스키마 `public`에서 [role]이 직접 받은 권한입니다(이름 → 권한 종류). */
        private fun Connection.privileges(
            role: String,
            kinds: List<String>,
        ): Map<String, Set<String>> =
            prepareStatement(
                """
                SELECT c.relname, a.privilege_type
                  FROM pg_class c CROSS JOIN LATERAL aclexplode(c.relacl) a
                 WHERE c.relnamespace = 'public'::regnamespace AND c.relkind::text = ANY (?)
                   AND a.grantee = (SELECT oid FROM pg_roles WHERE rolname = ?)
                """.trimIndent(),
            ).use {
                it.setArray(1, createArrayOf("text", kinds.toTypedArray()))
                it.setString(2, role)
                it.executeQuery().use { rs ->
                    val result = mutableMapOf<String, MutableSet<String>>()
                    while (rs.next()) result.getOrPut(rs.getString(1)) { mutableSetOf() }.add(rs.getString(2))
                    result
                }
            }

        /** 테이블 이름 → 그 테이블 컬럼이 쓰는 시퀀스(`serial`·identity)입니다. */
        private fun Connection.ownedSequences(): Map<String, List<String>> =
            prepareStatement(
                """
                SELECT t.relname, s.relname
                  FROM pg_depend d
                  JOIN pg_class s ON s.oid = d.objid AND s.relkind = 'S'
                  JOIN pg_class t ON t.oid = d.refobjid
                 WHERE d.classid = 'pg_class'::regclass AND d.refclassid = 'pg_class'::regclass AND d.deptype IN ('a', 'i')
                   AND t.relnamespace = 'public'::regnamespace AND s.relnamespace = 'public'::regnamespace
                """.trimIndent(),
            ).use {
                it.executeQuery().use { rs ->
                    val result = mutableMapOf<String, MutableList<String>>()
                    while (rs.next()) result.getOrPut(rs.getString(1)) { mutableListOf() }.add(rs.getString(2))
                    result
                }
            }
    }
}
