package kr.co.gscode.management.lifecycle.backup

import org.springframework.stereotype.Component
import java.nio.file.Files
import java.nio.file.Path

/** 셸을 거치지 않고 PostgreSQL 도구를 실행한다. 비밀번호는 인자가 아닌 자식 프로세스 환경으로만 전달한다. */
@Component
class PostgresTableDump(
    private val properties: BackupProperties,
    private val process: PgBackupProcess = PgBackupProcess(properties),
) {
    fun precheck(tables: List<BackupTable>) {
        withDump(tables, schemaOnly = true) { }
    }

    fun <T> withDump(
        tables: List<BackupTable>,
        schemaOnly: Boolean = false,
        consume: (Path) -> T,
    ): T {
        require(tables.isNotEmpty()) { "백업 대상 테이블이 없습니다" }
        require(properties.database.isNotBlank() && properties.username.isNotBlank()) { "백업 DB 접속 설정이 필요합니다" }
        val file = Files.createTempFile("gscode-backup-", ".dump")
        try {
            val command =
                mutableListOf(
                    properties.pgDump,
                    "--no-password",
                    "--format=custom",
                    "--no-owner",
                    "--no-acl",
                    "--strict-names",
                    "--lock-wait-timeout=10000",
                    "--file=$file",
                )
            if (schemaOnly) command += "--schema-only"
            command += tables.map { "--table-and-children=${it.pattern}" }
            run(command)
            check(Files.size(file) > 0) { "빈 백업 파일입니다" }
            run(listOf(properties.pgRestore, "--list", file.toString()))
            return consume(file)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    /**
     * 덤프 파일의 테이블을 지우고 다시 만들어 데이터를 되살린다(복구 9.3.12). 한 트랜잭션이라 실패하면 아무것도 바뀌지 않는다.
     * 소유자·권한은 덤프에 넣지 않았으므로(--no-owner, --no-acl) 접속 계정이 소유한다.
     */
    fun restore(file: Path) {
        require(properties.database.isNotBlank() && properties.username.isNotBlank()) { "백업 DB 접속 설정이 필요합니다" }
        run(listOf(properties.pgRestore, "--list", file.toString()))
        run(
            listOf(
                properties.pgRestore,
                "--no-password",
                "--clean",
                "--if-exists",
                "--no-owner",
                "--no-acl",
                "--single-transaction",
                "--exit-on-error",
                "--dbname=${properties.database}",
                file.toString(),
            ),
        )
    }

    private fun run(command: List<String>) =
        process.execute(
            command,
            mapOf(
                "PGHOST" to properties.host,
                "PGPORT" to properties.port.toString(),
                "PGDATABASE" to properties.database,
                "PGUSER" to properties.username,
                "PGPASSWORD" to properties.password,
                "PGSSLMODE" to properties.sslMode,
                "PGCONNECT_TIMEOUT" to "10",
            ),
        )

    /** 앱 DB 전체를 백업한다. 자격 증명은 자식 프로세스 환경으로만 넘기고, 감사에서 구분하도록 접속 이름을 붙인다. */
    fun <T> withDatabaseDump(
        database: String,
        username: String,
        password: String,
        sslMode: String,
        schemaOnly: Boolean = false,
        consume: (Path) -> T,
    ): T {
        val file = Files.createTempFile("gscode-app-backup-", ".dump")
        try {
            val command =
                mutableListOf(
                    properties.pgDump,
                    "--no-password",
                    "--format=custom",
                    "--no-owner",
                    "--no-acl",
                    "--exclude-schema=gscode_guard",
                    "--lock-wait-timeout=10000",
                    "--file=$file",
                )
            if (schemaOnly) command += "--schema-only"
            process.execute(
                command,
                mapOf(
                    "PGHOST" to properties.host,
                    "PGPORT" to properties.port.toString(),
                    "PGDATABASE" to database,
                    "PGUSER" to username,
                    "PGPASSWORD" to password,
                    "PGSSLMODE" to sslMode,
                    "PGCONNECT_TIMEOUT" to "10",
                    "PGAPPNAME" to APP_DB_APPLICATION_NAME,
                ),
            )
            check(Files.size(file) > 0) { "빈 백업 파일입니다" }
            process.execute(listOf(properties.pgRestore, "--list", file.toString()), emptyMap())
            return consume(file)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    companion object {
        const val APP_DB_APPLICATION_NAME = "gscode-ops-backup"
    }
}
