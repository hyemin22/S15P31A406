package kr.co.gscode.management.lifecycle.backup

import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

/** 테이블·앱 DB 백업이 공유하는 실행기. 셸을 거치지 않고 비밀번호와 도구 오류 원문을 출력하지 않는다. */
@Component
class PgBackupProcess(
    private val properties: BackupProperties,
) {
    /** 제한 시간이 지나면 자식 프로세스까지 종료한다. */
    fun execute(
        command: List<String>,
        environment: Map<String, String>,
    ) {
        require(!properties.timeout.isNegative && !properties.timeout.isZero) { "백업 제한 시간은 양수여야 합니다" }
        val process =
            ProcessBuilder(command)
                .apply {
                    redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    redirectError(ProcessBuilder.Redirect.DISCARD)
                    environment().putAll(environment)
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
