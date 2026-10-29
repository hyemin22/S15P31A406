package kr.co.gscode.management.lifecycle.backup

import org.springframework.stereotype.Component
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** 셸을 거치지 않고 PostgreSQL 도구를 실행한다. 비밀번호는 인자가 아닌 자식 프로세스 환경으로만 전달한다. */
@Component
class PostgresTableDump(
    private val properties: BackupProperties,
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

    private fun run(command: List<String>) {
        require(!properties.timeout.isNegative && !properties.timeout.isZero) { "백업 제한 시간은 양수여야 합니다" }
        val process =
            ProcessBuilder(command)
                .apply {
                    // 도구의 오류 출력에는 연결 정보 등이 포함될 수 있으므로 원문을 로그·예외에 싣지 않는다.
                    redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    redirectError(ProcessBuilder.Redirect.DISCARD)
                    environment().putAll(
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
                }.start()
        try {
            check(process.waitFor(properties.timeout.toMillis(), TimeUnit.MILLISECONDS)) { "PostgreSQL 백업 도구 실행 시간이 초과되었습니다" }
            check(process.exitValue() == 0) { "PostgreSQL 백업 도구가 실패했습니다(exit=${process.exitValue()})" }
        } finally {
            if (process.isAlive) {
                process.descendants().forEach { it.destroyForcibly() }
                process.destroyForcibly()
                process.waitFor()
            }
        }
    }
}
