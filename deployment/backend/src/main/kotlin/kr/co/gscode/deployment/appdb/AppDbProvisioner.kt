package kr.co.gscode.deployment.appdb

import kr.co.gscode.deployment.appdb.AppDbNames.quote
import kr.co.gscode.deployment.appdb.guard.SizeGuard
import org.slf4j.LoggerFactory
import java.sql.Connection
import java.time.Duration

/**
 * DB 제공 계정(`gscode_app_provisioner`)으로 앱 DB와 역할을 만들고 지웁니다(ADR 0035 2·5·13절).
 *
 * - DB·역할 단위 SQL(`CREATE DATABASE`, `CREATE ROLE`, 역할 소속)은 기본 DB(`postgres`)에 접속해 실행합니다.
 * - 앱 DB 안의 준비(스키마 `public` 소유 넘기기, 크기 확인 함수)는 그 앱 DB에 DB 제공 계정으로 접속해 실행하고,
 *   관리 계정의 기본 권한은 `SET ROLE`로 관리 계정이 되어 겁니다(`createrole_self_grant = 'set'`).
 * - 모든 작업은 다시 실행해도 같은 결과입니다. 중간에 실패한 작업을 다시 부를 수 있습니다.
 */
class AppDbProvisioner(
    private val connector: AppDbConnector,
    private val credentials: AppDbCredentials,
    private val properties: AppDbProperties,
    private val sleeper: (Duration) -> Unit = { Thread.sleep(it.toMillis()) },
    private val clock: () -> Long = System::nanoTime,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val provisioner = properties.provisionerUser

    /**
     * 앱의 역할 여섯 개를 만들거나 설정을 맞춥니다(로그인 넷 + 쓰기 묶음 둘).
     * 연결 한도(제한 5, 관리 4), 문장 시간·임시 파일·느린 쿼리·pgaudit 범위(8·13·14절)를 역할에 겁니다.
     * 운영은 `rds_iam`을, 로컬은 HMAC 비밀번호를 줍니다.
     */
    fun ensureRoles(appId: Long) {
        maintenance { connection ->
            connection.transaction {
                connection.lockApp(appId)
                val pgaudit = connection.queryBoolean("SELECT EXISTS (SELECT 1 FROM pg_settings WHERE name = 'pgaudit.log')")
                AppDbEnv.entries.forEach { env ->
                    val write = AppDbNames.writeRole(appId, env)
                    if (!connection.roleExists(write)) connection.execute("CREATE ROLE ${quote(write)} NOLOGIN")
                    AppDbAccount.entries.forEach { account ->
                        val role = AppDbNames.role(appId, env, account)
                        if (!connection.roleExists(role)) connection.execute("CREATE ROLE ${quote(role)} LOGIN")
                        connection.execute(
                            "ALTER ROLE ${quote(role)} LOGIN CONNECTION LIMIT ${connectionLimit(env, account)}${passwordClause(role)}",
                        )
                        if (credentials.auth == AppDbAuth.IAM) connection.execute("GRANT rds_iam TO ${quote(role)}")
                        connection.execute("ALTER ROLE ${quote(role)} RESET default_transaction_read_only")
                        roleSettings(account, pgaudit).forEach { (name, value) ->
                            connection.execute("ALTER ROLE ${quote(role)} SET $name = '$value'")
                        }
                    }
                    connection.execute("GRANT ${quote(write)} TO ${quote(AppDbNames.role(appId, env, AppDbAccount.RW))}")
                }
            }
        }
        log.info("앱 DB 역할을 맞췄습니다. appId={} auth={}", appId, credentials.auth)
    }

    /** 앱의 역할을 모두 지웁니다(폐기). 앱 DB를 먼저 모두 지워야 합니다. */
    fun dropRoles(appId: Long) {
        maintenance { connection ->
            connection.transaction {
                connection.lockApp(appId)
                AppDbNames.allRoles(appId).forEach { connection.execute("DROP ROLE IF EXISTS ${quote(it)}") }
            }
        }
        log.info("앱 DB 역할을 지웠습니다. appId={}", appId)
    }

    /**
     * 빈 앱 DB를 만들고 권한·크기 확인 함수·기본 권한을 적용합니다. 이미 있으면 만들기를 건너뛰고 설정만 다시 적용합니다.
     * 그 환경의 관리 계정만 `CONNECT`·`CREATE`·`TEMP`, 제한 계정은 `CONNECT`만 가집니다.
     */
    fun createDatabase(
        appId: Long,
        env: AppDbEnv,
        name: String,
    ) {
        AppDbNames.requireDatabaseName(name)
        val admin = AppDbNames.role(appId, env, AppDbAccount.ADMIN)
        val rw = AppDbNames.role(appId, env, AppDbAccount.RW)
        maintenance { connection ->
            // CREATE DATABASE는 트랜잭션 안에서 실행할 수 없습니다.
            if (!connection.databaseExists(name)) connection.execute("CREATE DATABASE ${quote(name)}")
            connection.execute("REVOKE ALL ON DATABASE ${quote(name)} FROM PUBLIC")
            connection.execute("GRANT CONNECT, CREATE, TEMP ON DATABASE ${quote(name)} TO ${quote(admin)}")
            connection.execute("GRANT CONNECT ON DATABASE ${quote(name)} TO ${quote(rw)}")
        }
        connector.withConnection(name, provisioner) { connection ->
            connection.transaction {
                connection.execute("ALTER SCHEMA public OWNER TO ${quote(admin)}")
                connection.execute("REVOKE ALL ON SCHEMA public FROM PUBLIC")
                connection.execute("GRANT USAGE ON SCHEMA public TO ${quote(rw)}, ${quote(AppDbNames.writeRole(appId, env))}")
                SizeGuard.installStatements(properties.capacity.perDatabase.toBytes(), admin).forEach(connection::execute)
            }
        }
        applyGrants(appId, env, name)
        log.info("앱 DB를 만들었습니다. appId={} env={} database={}", appId, env, name)
    }

    /**
     * 관리 계정이 만드는 객체의 기본 권한과, 이미 있는 객체의 권한을 적용합니다. 기본 권한은 DB마다 따로라서 복원한 뒤에도 다시 부릅니다(2절).
     * 제한 계정은 테이블 `SELECT`, 쓰기 묶음은 `INSERT`·`UPDATE`·`DELETE`와 시퀀스 `USAGE`·`SELECT`입니다. `TRUNCATE`·DDL은 주지 않습니다.
     */
    fun applyGrants(
        appId: Long,
        env: AppDbEnv,
        name: String,
    ) {
        AppDbNames.requireDatabaseName(name)
        val admin = quote(AppDbNames.role(appId, env, AppDbAccount.ADMIN))
        val rw = quote(AppDbNames.role(appId, env, AppDbAccount.RW))
        val write = quote(AppDbNames.writeRole(appId, env))
        connector.withConnection(name, provisioner) { connection ->
            connection.transaction {
                connection.execute("SET LOCAL ROLE $admin")
                connection.execute("ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT ON TABLES TO $rw")
                connection.execute("ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT INSERT, UPDATE, DELETE ON TABLES TO $write")
                connection.execute("ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO $write")
                connection.execute("GRANT SELECT ON ALL TABLES IN SCHEMA public TO $rw")
                connection.execute("GRANT INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO $write")
                connection.execute("GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO $write")
            }
        }
    }

    /** 앱 DB를 지웁니다. 남은 연결은 끊습니다(`WITH (FORCE)`). 없으면 아무것도 하지 않습니다. */
    fun dropDatabase(name: String) {
        AppDbNames.requireDatabaseName(name)
        maintenance { it.execute("DROP DATABASE IF EXISTS ${quote(name)} WITH (FORCE)") }
        log.info("앱 DB를 지웠습니다. database={}", name)
    }

    fun databaseExists(name: String): Boolean = maintenance { it.databaseExists(AppDbNames.requireDatabaseName(name)) }

    /** 중단 백업 전에 앱 연결을 닫고 남은 관리 작업도 끊는다. 이후 백업 연결만 관리 계정으로 새로 연다. */
    fun quiesce(
        appId: Long,
        env: AppDbEnv,
        name: String,
    ) {
        closeForApp(appId, env, name)
        val admin = AppDbNames.role(appId, env, AppDbAccount.ADMIN)
        maintenance { connection ->
            connection.execute("ALTER ROLE ${quote(admin)} SET default_transaction_read_only = 'on'")
            connection
                .queryLongs("SELECT pid FROM pg_stat_activity WHERE usename = ? AND datname = ?", admin, name)
                .forEach { connection.terminate(it) }
        }
    }

    /**
     * 공개 DB 쓰기 잠금(5절): 공개 제한 계정에서 쓰기 묶음을 뺍니다. 열린 세션도 다음 문장부터 쓰기가 막히고(42501) 읽기는 계속됩니다.
     * 이미 쓰기를 시작한 트랜잭션은 [AppDbProperties.writeDrainTimeout]까지 기다린 뒤 그 세션만 끊고, 끊은 세션 수를 돌려줍니다.
     */
    fun lockWrites(appId: Long): Int {
        val rw = AppDbNames.role(appId, AppDbEnv.PROD, AppDbAccount.RW)
        return maintenance { connection ->
            connection.execute("REVOKE ${quote(AppDbNames.writeRole(appId, AppDbEnv.PROD))} FROM ${quote(rw)}")
            val deadline = clock() + properties.writeDrainTimeout.toNanos()
            var writers = connection.writingSessions(rw)
            while (writers.isNotEmpty() && clock() < deadline) {
                sleeper(DRAIN_POLL)
                writers = connection.writingSessions(rw)
            }
            writers.forEach { connection.terminate(it) }
            log.info("공개 DB 쓰기를 잠갔습니다. appId={} terminatedWriters={}", appId, writers.size)
            writers.size
        }
    }

    /** 쓰기 잠금을 풉니다(5절 「해제」, 전환 실패 처리). 이미 풀려 있으면 그대로입니다. */
    fun unlockWrites(appId: Long) {
        val rw = AppDbNames.role(appId, AppDbEnv.PROD, AppDbAccount.RW)
        maintenance { it.execute("GRANT ${quote(AppDbNames.writeRole(appId, AppDbEnv.PROD))} TO ${quote(rw)}") }
        log.info("공개 DB 쓰기 잠금을 풀었습니다. appId={}", appId)
    }

    /**
     * 교체된 DB에서 그 환경 제한 계정의 `CONNECT`를 회수하고 남은 세션을 끊어, 끊은 세션 수를 돌려줍니다.
     * 이전 pod가 이전 DB에 쓰지 못하게 한 뒤 잠금을 풉니다(5절 「해제」). 관리 계정의 접속(백업)은 그대로 둡니다.
     */
    fun closeForApp(
        appId: Long,
        env: AppDbEnv,
        name: String,
    ): Int {
        AppDbNames.requireDatabaseName(name)
        val rw = AppDbNames.role(appId, env, AppDbAccount.RW)
        return maintenance { connection ->
            connection.execute("REVOKE CONNECT ON DATABASE ${quote(name)} FROM ${quote(rw)}")
            val sessions = connection.queryLongs("SELECT pid FROM pg_stat_activity WHERE usename = ? AND datname = ?", rw, name)
            sessions.forEach { connection.terminate(it) }
            sessions.size
        }
    }

    /** 앱 DB 크기(바이트)를 DB 이름별로 잽니다(1분 측정, 13절). */
    fun databaseSizes(): Map<String, Long> =
        maintenance { connection ->
            connection
                .prepareStatement("SELECT datname, pg_database_size(datname) FROM pg_database WHERE datname LIKE 'app\\_%'")
                .use { statement ->
                    statement.executeQuery().use { rs ->
                        generateSequence { if (rs.next()) rs.getString(1) to rs.getLong(2) else null }.toMap()
                    }
                }
        }

    private fun <T> maintenance(block: (Connection) -> T): T = connector.withConnection(properties.maintenanceDatabase, provisioner, block)

    private fun passwordClause(role: String): String =
        when (credentials) {
            is PasswordAppDbCredentials -> " PASSWORD '${credentials.rolePassword(role)}'"
            else -> ""
        }

    /** 같은 앱의 역할 작업이 겹치지 않게 합니다(트랜잭션이 끝나면 풀림). */
    private fun Connection.lockApp(appId: Long) {
        prepareStatement("SELECT pg_advisory_xact_lock($ROLE_LOCK_CLASS, ?)").use {
            it.setInt(1, appId.toInt())
            it.execute()
        }
    }

    /** 쓰기를 시작한 트랜잭션만 자기 트랜잭션 ID에 잠금(transactionid)을 가집니다. pg_locks는 다른 계정의 세션도 보입니다. */
    private fun Connection.writingSessions(user: String): List<Long> =
        queryLongs(
            """
            SELECT DISTINCT a.pid FROM pg_stat_activity a
            JOIN pg_locks l ON l.pid = a.pid AND l.locktype = 'transactionid' AND l.mode = 'ExclusiveLock' AND l.granted
            WHERE a.usename = ?
            """.trimIndent(),
            user,
        )

    private fun Connection.terminate(pid: Long) {
        prepareStatement("SELECT pg_terminate_backend(?::int)").use {
            it.setLong(1, pid)
            it.execute()
        }
    }

    companion object {
        /** `pg_advisory_xact_lock(클래스, 앱 ID)`의 클래스 값("ADBR")입니다. */
        private const val ROLE_LOCK_CLASS = 0x41444252
        private val DRAIN_POLL: Duration = Duration.ofMillis(200)

        /**
         * 역할별 연결 한도(7절)입니다. 공개 제한 계정은 공용 데이터 DB 연결(pod마다 하나 더, ADR 0041)까지 쓰므로
         * pod 1 + 롤링 재시작 중 새 pod 1에 연결 둘씩과 SQL 콘솔 1을 더해 5입니다. 확인용 제한 계정도 개발용 샘플 DB 연결
         * (ADR 0056)을 같은 방식으로 쓰므로 5입니다.
         */
        fun connectionLimit(
            env: AppDbEnv,
            account: AppDbAccount,
        ): Int =
            when (account) {
                AppDbAccount.RW -> 5
                AppDbAccount.ADMIN -> 4
            }

        /** 역할에 거는 설정(8·13·14절)입니다. pgaudit가 없는 서버(로컬)는 `pgaudit.log`를 빼고 겁니다. */
        fun roleSettings(
            account: AppDbAccount,
            pgaudit: Boolean,
        ): List<Pair<String, String>> {
            val settings =
                when (account) {
                    AppDbAccount.RW ->
                        listOf(
                            "statement_timeout" to "30s",
                            "temp_file_limit" to "256MB",
                            "log_min_duration_statement" to "1s",
                        )
                    AppDbAccount.ADMIN -> listOf("temp_file_limit" to "512MB", "log_min_duration_statement" to "1s")
                }
            val audit =
                when (account) {
                    AppDbAccount.RW -> "ddl, role"
                    AppDbAccount.ADMIN -> "ddl, write, role"
                }
            return if (pgaudit) settings + ("pgaudit.log" to audit) else settings
        }
    }
}

internal fun Connection.execute(sql: String) {
    createStatement().use { it.execute(sql) }
}

internal fun Connection.queryBoolean(sql: String): Boolean =
    createStatement().use { statement -> statement.executeQuery(sql).use { it.next() && it.getBoolean(1) } }

internal fun Connection.queryLongs(
    sql: String,
    vararg params: String,
): List<Long> =
    prepareStatement(sql).use { statement ->
        params.forEachIndexed { index, value -> statement.setString(index + 1, value) }
        statement.executeQuery().use { rs -> generateSequence { if (rs.next()) rs.getLong(1) else null }.toList() }
    }

internal fun Connection.roleExists(role: String): Boolean =
    prepareStatement("SELECT 1 FROM pg_roles WHERE rolname = ?").use { statement ->
        statement.setString(1, role)
        statement.executeQuery().use { it.next() }
    }

internal fun Connection.databaseExists(name: String): Boolean =
    prepareStatement("SELECT 1 FROM pg_database WHERE datname = ?").use { statement ->
        statement.setString(1, name)
        statement.executeQuery().use { it.next() }
    }

internal fun <T> Connection.transaction(block: () -> T): T {
    val autoCommit = autoCommit
    this.autoCommit = false
    try {
        val result = block()
        commit()
        return result
    } catch (e: Exception) {
        rollback()
        throw e
    } finally {
        this.autoCommit = autoCommit
    }
}
