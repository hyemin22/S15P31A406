package kr.co.gscode.management.lifecycle.backup

import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import software.amazon.awssdk.services.s3.model.S3Exception
import java.nio.file.Files
import java.nio.file.Path
import java.time.OffsetDateTime
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class S3BackupStoreTest {
    @TempDir
    lateinit var directory: Path
    private val previous = mutableMapOf<String, String?>()

    @Test
    fun `복구한 중단 백업은 이전 객체 버전까지 지우고 다른 앱과 비슷한 키는 보존한다`() {
        BackupS3Server().use { server ->
            val properties = BackupProperties(mode = "app-db", bucket = "backups", endpoint = server.endpoint)
            S3BackupStore(properties).use { store ->
                val key = store.put(operation(), Files.write(directory.resolve("stopped.dump"), byteArrayOf(1, 2)))
                server.previousVersions[key] = listOf("old-version")
                server.objects["$key.extra"] = server.objects.getValue(key)
                server.objects["stopped/8/other.dump"] = server.objects.getValue(key)
                assertFailsWith<IllegalArgumentException> { store.delete(8, key) }
                store.delete(7, key)
                store.delete(7, key)
                assertEquals(setOf("$key.extra", "stopped/8/other.dump"), server.objects.keys)
                assertTrue(server.previousVersions[key].isNullOrEmpty())
                assertEquals(2, server.deletes)
            }
        }
    }

    @Test
    fun `백업 객체 버전 삭제 오류는 성공으로 숨기지 않는다`() {
        BackupS3Server().use { server ->
            val properties = BackupProperties(mode = "app-db", bucket = "backups", endpoint = server.endpoint)
            S3BackupStore(properties).use { store ->
                val key = store.put(operation(), Files.write(directory.resolve("stopped.dump"), byteArrayOf(1, 2)))
                server.failDeletes = true
                assertFailsWith<IllegalStateException> { store.delete(7, key) }
                assertTrue(server.objects.containsKey(key))
            }
        }
    }

    @BeforeEach
    fun credentials() {
        for (name in listOf("aws.accessKeyId", "aws.secretAccessKey")) {
            previous[name] = System.getProperty(name)
            System.setProperty(name, "local-test")
        }
    }

    @AfterEach
    fun restoreCredentials() {
        previous.forEach { (name, value) -> if (value == null) System.clearProperty(name) else System.setProperty(name, value) }
    }

    @Test
    fun `업로드한 바이트와 SSE-KMS 메타데이터를 보존하고 새 인스턴스에서도 찾는다`() {
        BackupS3Server().use { server ->
            val props = BackupProperties(bucket = "backups", endpoint = server.endpoint, kmsKeyId = "test-key")
            val file = Files.write(directory.resolve("test.dump"), byteArrayOf(1, 2, 3))
            S3BackupStore(props).use { store ->
                assertNull(store.find(operation()))
                val key = store.put(operation(), file)
                assertEquals("backup/7/20261025120000.dump", key)
                val value = server.objects.getValue(key)
                assertContentEquals(Files.readAllBytes(file), value.bytes)
                assertEquals("aws:kms", value.encryption)
                assertEquals("test-key", value.kmsKey)
                S3BackupStore(props).use { assertEquals(key, it.find(operation())) }
            }
        }
    }

    @Test
    fun `같은 키를 조건부로 저장하고 다른 작업의 덤프는 덮어쓰지 않는다`() {
        BackupS3Server().use { server ->
            S3BackupStore(BackupProperties(bucket = "backups", endpoint = server.endpoint)).use { store ->
                val file = Files.write(directory.resolve("test.dump"), byteArrayOf(1, 2, 3))
                val key = store.put(operation(), file)
                Files.write(file, byteArrayOf(9, 8, 7, 6))
                assertEquals(key, store.put(operation(), file))
                assertContentEquals(byteArrayOf(1, 2, 3), server.objects.getValue(key).bytes)
                assertEquals(1, server.puts)
                assertFailsWith<IllegalStateException> { store.put(operation().copy(startedEventId = 99), file) }
                assertEquals("11", server.objects.getValue(key).eventId)
            }
        }
    }

    @Test
    fun `권한 오류는 백업 없음으로 숨기지 않고 빈 파일도 거절한다`() {
        BackupS3Server().use { server ->
            S3BackupStore(BackupProperties(bucket = "backups", endpoint = server.endpoint)).use { store ->
                server.failHeads = true
                assertFailsWith<S3Exception> { store.find(operation()) }
                assertFailsWith<IllegalArgumentException> { store.put(operation(), Files.createFile(directory.resolve("empty"))) }
                server.failHeads = false
                server.failUploads = true
                assertFailsWith<S3Exception> { store.put(operation(), Files.write(directory.resolve("dump"), byteArrayOf(1))) }
                assertTrue(server.objects.isEmpty())
            }
        }
    }

    @Test
    fun `쓰기 사전 점검은 점검 접두사에 올리기만 하고 지우지 않는다`() {
        BackupS3Server().use { server ->
            S3BackupStore(BackupProperties(bucket = "backups", endpoint = server.endpoint)).use { store ->
                store.precheck()
                // 운영 관리 역할에는 삭제 권한이 없어 지우지 않는다. 버킷 수명 주기가 하루 뒤 지운다.
                assertEquals(0, server.deletes)
                assertTrue(
                    server.objects.keys
                        .single()
                        .startsWith(S3BackupStore.CHECK_PREFIX),
                )
            }
        }
    }

    @Test
    fun `버킷 설정이 없으면 진행하지 않는다`() {
        S3BackupStore(BackupProperties()).use { store ->
            assertFailsWith<IllegalArgumentException> { store.find(operation()) }
        }
    }

    companion object {
        fun operation() = RunningOperation(7, Operation.STOP, 11, null, null, OffsetDateTime.parse("2026-10-25T12:00:00+09:00"))
    }
}
