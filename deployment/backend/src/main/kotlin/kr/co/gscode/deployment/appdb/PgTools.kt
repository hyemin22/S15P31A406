package kr.co.gscode.deployment.appdb

import kr.co.gscode.deployment.appdb.guard.SizeGuard
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * PostgreSQL 16 클라이언트 도구(`pg_dump`, `pg_restore`)로 앱 DB를 복제·백업·복원합니다(ADR 0035 5·6절).
 *
 * - 셸을 거치지 않고 실행하며, 접속 정보(IAM 토큰 포함)는 명령 인자가 아니라 자식 프로세스 환경([PgEndpoint.environment])으로만 넘깁니다.
 * - 덤프는 `--no-owner --no-privileges --exclude-schema=gscode_guard`입니다. 크기 확인 함수는 대상 DB를 만들 때 먼저 만들어 두므로,
 *   덤프에 든 트리거 정의가 그대로 복원됩니다. 권한은 복원한 뒤 [AppDbProvisioner.applyGrants]로 다시 적용합니다.
 * - 복원은 대상 관리 계정으로 한 트랜잭션에서 하고 오류가 나면 바로 멈춥니다.
 * - 도구의 오류 출력은 값(제약 위반의 `DETAIL` 등)이 들어갈 수 있어 오류 줄의 첫 문장만 예외에 담고 나머지는 버립니다.
 */
class PgTools(
    binDir: String,
    private val timeout: Duration,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val pgDump = tool(binDir, "pg_dump")
    private val pgRestore = tool(binDir, "pg_restore")

    /** [source]를 [target]으로 복제합니다(`pg_dump -Fc | pg_restore`). [target]은 빈 앱 DB여야 합니다. */
    fun clone(
        source: PgEndpoint,
        target: PgEndpoint,
    ) {
        val stderr = List(2) { Files.createTempFile("gscode-app-db-", ".err") }
        try {
            val processes =
                ProcessBuilder.startPipeline(
                    listOf(
                        builder(dumpCommand(), source).redirectError(stderr[0].toFile()),
                        builder(restoreCommand(target), target)
                            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                            .redirectError(stderr[1].toFile()),
                    ),
                )
            await(processes, listOf("pg_dump", "pg_restore"), stderr)
        } finally {
            stderr.forEach(Files::deleteIfExists)
        }
    }

    /** [source]를 custom 형식으로 [file]에 덤프합니다(백업). */
    fun dump(
        source: PgEndpoint,
        file: Path,
    ) {
        run("pg_dump", builder(dumpCommand(), source).redirectOutput(file.toFile()))
        check(Files.size(file) > 0) { "pg_dump가 빈 파일을 만들었습니다." }
    }

    /** 덤프 파일을 읽을 수 있는지 `pg_restore --list`로 확인합니다(백업 검증). */
    fun verify(file: Path) {
        run(
            "pg_restore --list",
            ProcessBuilder(pgRestore, "--list")
                .redirectInput(file.toFile())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD),
        )
    }

    /** 덤프 파일을 빈 앱 DB [target]에 복원합니다(롤백 복원). */
    fun restore(
        file: Path,
        target: PgEndpoint,
    ) {
        run(
            "pg_restore",
            builder(restoreCommand(target), target)
                .redirectInput(file.toFile())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD),
        )
    }

    private fun dumpCommand(): List<String> =
        listOf(
            pgDump,
            "--no-password",
            "--format=custom",
            "--no-owner",
            "--no-privileges",
            "--exclude-schema=${SizeGuard.SCHEMA}",
            "--lock-wait-timeout=$LOCK_WAIT_MILLIS",
        )

    private fun restoreCommand(target: PgEndpoint): List<String> =
        listOf(
            pgRestore,
            "--no-password",
            "--no-owner",
            "--no-privileges",
            "--role=${target.user}",
            "--exit-on-error",
            "--single-transaction",
            "--dbname=${target.database}",
        )

    private fun builder(
        command: List<String>,
        endpoint: PgEndpoint,
    ): ProcessBuilder = ProcessBuilder(command).apply { environment().putAll(endpoint.environment()) }

    private fun run(
        name: String,
        builder: ProcessBuilder,
    ) {
        val stderr = Files.createTempFile("gscode-app-db-", ".err")
        try {
            await(listOf(builder.redirectError(stderr.toFile()).start()), listOf(name), listOf(stderr))
        } finally {
            Files.deleteIfExists(stderr)
        }
    }

    private fun await(
        processes: List<Process>,
        names: List<String>,
        stderr: List<Path>,
    ) {
        val deadline = System.nanoTime() + timeout.toNanos()
        try {
            processes.forEach { process ->
                val left = deadline - System.nanoTime()
                if (left <= 0 || !process.waitFor(left, TimeUnit.NANOSECONDS)) {
                    throw PgToolException("${names.joinToString(" | ")}이 ${timeout.toMinutes()}분 안에 끝나지 않았습니다.")
                }
            }
            // 파이프 한쪽이 실패하면 다른 쪽도 실패하므로 실패한 도구를 모두 적습니다.
            val failures =
                processes.indices.filter { processes[it].exitValue() != 0 }.map { index ->
                    val summary = errorSummary(stderr[index].toFile())
                    log.warn("PostgreSQL 도구가 실패했습니다. tool={} exitCode={} error={}", names[index], processes[index].exitValue(), summary)
                    "${names[index]}(exit=${processes[index].exitValue()}) $summary".trim()
                }
            if (failures.isNotEmpty()) throw PgToolException("PostgreSQL 도구가 실패했습니다: ${failures.joinToString(" / ")}")
        } finally {
            processes.filter { it.isAlive }.forEach { process ->
                process.descendants().forEach { it.destroyForcibly() }
                process.destroyForcibly()
            }
        }
    }

    companion object {
        private const val LOCK_WAIT_MILLIS = 10_000
        private const val MAX_SUMMARY = 300

        private fun tool(
            binDir: String,
            name: String,
        ): String = if (binDir.isBlank()) name else File(binDir, name).path

        /** 오류 출력에서 첫 오류 줄만 남깁니다. `DETAIL`·`CONTEXT` 줄(행 값이 들어갈 수 있음)은 버립니다. */
        internal fun errorSummary(file: File): String =
            file
                .takeIf { it.exists() }
                ?.useLines { lines -> lines.firstOrNull { it.contains("error:", ignoreCase = true) || it.contains("FATAL:") } }
                ?.substringBefore("DETAIL:")
                ?.trim()
                ?.take(MAX_SUMMARY)
                .orEmpty()
    }
}

/** PostgreSQL 도구가 실패했거나 제한 시간을 넘었습니다. 메시지에는 비밀번호·행 값이 없습니다. */
class PgToolException(
    message: String,
) : RuntimeException(message)
