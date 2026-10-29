package kr.co.gscode.deployment.appenv

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.slf4j.LoggerFactory
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * 로컬 E2E용 저장소입니다. 로컬에는 Parameter Store와 External Secrets가 없으므로, 값을 Docker Desktop Kubernetes의 앱 Namespace에
 * Secret `app-env`로 바로 둡니다. 앱 차트는 ExternalSecret 없이 이 Secret을 envFrom으로 읽습니다(ADR 0034 「로컬 E2E」).
 *
 * - 비밀정보 여부·버전·수정 일시는 Secret의 주석 [META_ANNOTATION](JSON)에 둡니다. 비밀정보 값은 목록에 돌려주지 않습니다.
 * - 첫 확인용 배포 전이면 Namespace가 없으므로 Argo CD와 같은 표시(`gscode.co.kr/managed`)로 함께 만듭니다.
 * - kubectl에는 값을 명령 인자가 아니라 표준 입력으로 넘깁니다. 실패하면 종료 코드와 오류 첫 줄만 로그에 남깁니다.
 */
class KubectlAppEnvStore(
    private val context: String,
    private val jsonMapper: JsonMapper,
    private val runner: KubectlRunner,
    private val clock: () -> OffsetDateTime = { OffsetDateTime.now(ZoneId.of("Asia/Seoul")) },
) : AppEnvStore {
    private val log = LoggerFactory.getLogger(javaClass)

    override val isEnabled: Boolean = true

    override fun list(projectId: Long): List<StoredAppEnv> {
        val secret = read(projectId) ?: return emptyList()
        return secret.entries.map { (key, entry) ->
            StoredAppEnv(
                key,
                if (entry.meta.secret) null else entry.value,
                entry.meta.secret,
                entry.meta.version.toString(),
                entry.meta.updatedAt,
            )
        }
    }

    override fun put(
        projectId: Long,
        key: String,
        value: String,
        secret: Boolean,
    ) {
        val entries = read(projectId)?.entries.orEmpty().toMutableMap()
        val version = (entries[key]?.meta?.version ?: 0) + 1
        entries[key] = Entry(value, Meta(secret, version, clock()))
        apply(projectId, entries)
        log.info("앱 환경 변수를 로컬 Secret에 저장했습니다. projectId={} key={} secret={}", projectId, key, secret)
    }

    override fun delete(
        projectId: Long,
        keys: Collection<String>,
    ) {
        val current = read(projectId) ?: return
        val entries = current.entries.filterKeys { it !in keys }
        if (entries.size == current.entries.size) return
        apply(projectId, entries)
        log.info("앱 환경 변수를 로컬 Secret에서 지웠습니다. projectId={} keys={}", projectId, keys.sorted())
    }

    private fun read(projectId: Long): StoredSecret? {
        val result = kubectl(listOf("get", "secret", SECRET_NAME, "-n", namespace(projectId), "-o", "json", "--ignore-not-found"), null)
        if (result.isBlank()) return null
        val root = jsonMapper.readTree(result)
        val metaText =
            root
                .path("metadata")
                .path("annotations")
                .path(META_ANNOTATION)
                .asString("")
        val metas = if (metaText.isBlank()) jsonMapper.createObjectNode() else jsonMapper.readTree(metaText)
        val data = root.path("data")
        val entries =
            data.propertyNames().sorted().associateWith { key ->
                val meta = metas.path(key)
                Entry(
                    String(Base64.getDecoder().decode(data.path(key).asString("")), Charsets.UTF_8),
                    Meta(
                        meta.path("secret").asBoolean(true),
                        meta.path("version").asLong(1),
                        meta
                            .path("updatedAt")
                            .asString("")
                            .ifBlank { null }
                            ?.let(OffsetDateTime::parse),
                    ),
                )
            }
        return StoredSecret(entries)
    }

    private fun apply(
        projectId: Long,
        entries: Map<String, Entry>,
    ) {
        val namespace = namespace(projectId)
        val list = jsonMapper.createObjectNode().put("apiVersion", "v1").put("kind", "List")
        val items = list.putArray("items")
        items.addObject().apply {
            put("apiVersion", "v1")
            put("kind", "Namespace")
            putObject("metadata").put("name", namespace).putObject("labels").put("gscode.co.kr/managed", "true")
        }
        items.addObject().apply {
            put("apiVersion", "v1")
            put("kind", "Secret")
            put("type", "Opaque")
            val metadata = putObject("metadata").put("name", SECRET_NAME).put("namespace", namespace)
            val metas = jsonMapper.createObjectNode()
            entries.forEach { (key, entry) ->
                metas.putObject(key).put("secret", entry.meta.secret).put("version", entry.meta.version).apply {
                    entry.meta.updatedAt?.let { put("updatedAt", it.toString()) }
                }
            }
            metadata.putObject("annotations").put(META_ANNOTATION, jsonMapper.writeValueAsString(metas))
            val data: ObjectNode = putObject("data")
            entries.forEach { (key, entry) -> data.put(key, Base64.getEncoder().encodeToString(entry.value.toByteArray(Charsets.UTF_8))) }
        }
        kubectl(listOf("apply", "-f", "-"), jsonMapper.writeValueAsString(list))
    }

    private fun kubectl(
        args: List<String>,
        stdin: String?,
    ): String {
        val result =
            try {
                runner.run(listOf("--context", context) + args, stdin)
            } catch (e: Exception) {
                log.error("kubectl을 실행하지 못했습니다. command={} exception={}", args.first(), e.javaClass.simpleName)
                throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
            }
        if (result.exitCode != 0) {
            log.error(
                "kubectl이 실패했습니다. command={} exitCode={} error={}",
                args.first(),
                result.exitCode,
                result.stderr.lineSequence().firstOrNull(),
            )
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
        return result.stdout
    }

    private fun namespace(projectId: Long) = "app-$projectId"

    private class StoredSecret(
        val entries: Map<String, Entry>,
    )

    private class Entry(
        val value: String,
        val meta: Meta,
    )

    private data class Meta(
        val secret: Boolean,
        val version: Long,
        val updatedAt: OffsetDateTime?,
    )

    companion object {
        /** 앱 차트가 로컬에서 envFrom으로 읽는 Secret 이름입니다. */
        const val SECRET_NAME = "app-env"
        const val META_ANNOTATION = "gscode.co.kr/app-env-meta"
    }
}

/** kubectl 실행 결과입니다. */
data class KubectlResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
)

/** kubectl을 실행합니다. 테스트는 가짜로 바꿉니다. */
fun interface KubectlRunner {
    fun run(
        args: List<String>,
        stdin: String?,
    ): KubectlResult
}

/** 프로세스로 kubectl을 실행합니다. 20초 안에 끝나지 않으면 멈춥니다. */
class ProcessKubectlRunner(
    private val executable: String,
) : KubectlRunner {
    override fun run(
        args: List<String>,
        stdin: String?,
    ): KubectlResult {
        val process = ProcessBuilder(listOf(executable) + args).start()
        // 출력 버퍼가 차서 멈추지 않도록 표준 출력과 오류를 따로 읽습니다.
        val stdout = CompletableFuture.supplyAsync { process.inputStream.bufferedReader().readText() }
        val stderr = CompletableFuture.supplyAsync { process.errorStream.bufferedReader().readText() }
        process.outputStream.use { output -> stdin?.let { output.write(it.toByteArray(Charsets.UTF_8)) } }
        if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            return KubectlResult(-1, "", "kubectl이 ${TIMEOUT_SECONDS}초 안에 끝나지 않았습니다.")
        }
        return KubectlResult(
            process.exitValue(),
            stdout.get(TIMEOUT_SECONDS, TimeUnit.SECONDS),
            stderr.get(TIMEOUT_SECONDS, TimeUnit.SECONDS),
        )
    }

    private companion object {
        const val TIMEOUT_SECONDS = 20L
    }
}
