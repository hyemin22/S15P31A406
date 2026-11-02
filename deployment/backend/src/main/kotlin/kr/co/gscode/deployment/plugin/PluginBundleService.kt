package kr.co.gscode.deployment.plugin

import kr.co.gscode.deployment.gitlab.GitLabProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.mcp.McpResourceProperties
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper
import java.io.ByteArrayOutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Service
class PluginBundleService(
    private val mapper: JsonMapper,
    private val gitlab: GitLabProperties,
    private val mcp: McpResourceProperties,
    @Value("\${gscode.mcp.portal-url:https://localhost:5173}") private val portalUrl: String,
) {
    private val source: Map<String, ByteArray> by lazy {
        ZipInputStream(ClassPathResource("launcher/gscode-start.zip").inputStream).use { zip ->
            buildMap {
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory) put(entry.name, zip.readAllBytes())
                }
            }
        }
    }

    fun list(): List<PluginSummary> =
        listOf(
            PluginSummary(
                "gscode",
                "GSCode 시작 도우미",
                version(),
                listOf("WINDOWS_CODEX", "WINDOWS_CLAUDE"),
                "/api/v1/plugins/gscode/download",
            ),
        )

    fun download(
        pluginId: String,
        client: String = "codex",
        includeDocker: Boolean = false,
    ): ByteArray {
        if (pluginId != "gscode") throw BusinessException(ErrorCode.PLUGIN_NOT_FOUND)
        if (client !in setOf("codex", "claude")) throw BusinessException(ErrorCode.INVALID_REQUEST)
        val portal = validUrl(portalUrl)
        val gitlabUrl = validUrl(gitlab.baseUrl)
        val mcpUrl = validUrl(mcp.resource.ifBlank { "$portal/mcp" })
        val files = source.toMutableMap()
        val installer = if (client == "claude") "Install-GSCode-Claude.cmd" else "Install-GSCode-Codex.cmd"
        val installerContent = checkNotNull(files[installer])
        files.keys.removeIf { it.startsWith("Install-GSCode") && it != installer }
        files.remove(installer)
        val installerName = if (client == "claude") "GSCode-Claude-설치하기.cmd" else "GSCode-Codex-설치하기.cmd"
        files[installerName] = installerContent
        // 도우미 전용 마켓 이름. 사용자가 수동으로 등록한 gscode 마켓을 덮어쓰지 않습니다.
        val marketplace = "plugins/.agents/plugins/marketplace.json"
        val catalog = mapper.readTree(checkNotNull(files[marketplace]))
        (catalog as tools.jackson.databind.node.ObjectNode).put("name", "gscode-start")
        (catalog.path("plugins").get(0).path("policy") as tools.jackson.databind.node.ObjectNode).put("authentication", "ON_USE")
        files[marketplace] = mapper.writeValueAsBytes(catalog)
        val manifest =
            mapOf(
                "schemaVersion" to 1,
                "version" to version(),
                "client" to client,
                "includeDocker" to includeDocker,
                "portalUrl" to portal,
                "mcpUrl" to mcpUrl,
                "gitlabUrl" to gitlabUrl,
                "files" to files.filterKeys { it.startsWith("windows/") || it.startsWith("plugins/") }.mapValues { sha256(it.value) },
            )
        files["bundle.json"] = mapper.writeValueAsBytes(manifest)
        return ByteArrayOutputStream().use { output ->
            ZipOutputStream(output).use { zip ->
                files.toSortedMap().forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry(name).apply { time = 0 })
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            output.toByteArray()
        }
    }

    private fun version(): String = mapper.readTree(checkNotNull(source["plugins/gscode/plugin.json"])).path("version").asString()

    private fun validUrl(value: String): String {
        val uri = runCatching { URI.create(value) }.getOrNull()
        if (
            uri == null ||
            uri.host.isNullOrBlank() ||
            uri.userInfo != null ||
            uri.query != null ||
            uri.fragment != null ||
            !(uri.scheme == "https" || (uri.scheme == "http" && uri.host in setOf("localhost", "127.0.0.1")))
        ) {
            throw BusinessException(ErrorCode.PLUGIN_BUNDLE_UNAVAILABLE)
        }
        return value.trimEnd('/')
    }

    companion object {
        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

data class PluginSummary(
    val pluginId: String,
    val name: String,
    val version: String,
    val platforms: List<String>,
    val downloadPath: String,
)
