package kr.co.gscode.management.lifecycle.backup

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@EnabledOnOs(OS.LINUX, OS.MAC)
class PostgresTableDumpTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `멈춘 덤프 프로세스는 제한 시간에 종료하며 소비자를 실행하지 않는다`() {
        val pid = directory.resolve("pid")
        val tool = script("echo ${'$'}${'$'} > '$pid'\nexec sleep 30")
        val props =
            BackupProperties(
                database = "test",
                username = "test",
                pgDump = tool.toString(),
                timeout = Duration.ofSeconds(2),
            )
        val failure =
            assertFailsWith<IllegalStateException> {
                PostgresTableDump(props).withDump(listOf(BackupTable("public", "orders"))) { error("업로드하면 안 됨") }
            }
        assertTrue(failure.message.orEmpty().contains("초과"))
        val process = ProcessHandle.of(Files.readString(pid).trim().toLong())
        assertFalse(process.isPresent && process.get().isAlive)
    }

    @Test
    fun `명령 오류에 비밀번호나 도구 오류 원문을 노출하지 않는다`() {
        val tool = script("echo secret-value >&2\nexit 1")
        val props = BackupProperties(database = "test", username = "test", password = "secret-value", pgDump = tool.toString())
        val failure =
            assertFailsWith<IllegalStateException> {
                PostgresTableDump(props).withDump(listOf(BackupTable("public", "orders"))) { error("업로드하면 안 됨") }
            }
        assertFalse(failure.message.orEmpty().contains("secret-value"))
    }

    private fun script(body: String): Path =
        Files.writeString(directory.resolve("tool.sh"), "#!/bin/sh\n$body\n").also {
            check(it.toFile().setExecutable(true))
        }
}
