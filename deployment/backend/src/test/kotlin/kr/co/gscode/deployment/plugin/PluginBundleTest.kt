package kr.co.gscode.deployment.plugin

import kr.co.gscode.deployment.gitlab.GitLabProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.mcp.McpResourceProperties
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PluginBundleTest {
    private val mapper = JsonMapper.builder().build()

    @Test
    fun bundleContainsRuntimePluginAndChecksums() {
        val service = service()
        val bytes = service.download("gscode")
        val files = unzip(bytes)
        val manifest = mapper.readTree(files.getValue("bundle.json"))
        assertEquals("https://portal.example.com", manifest.path("portalUrl").asString())
        assertEquals("https://api.example.com/mcp", manifest.path("mcpUrl").asString())
        assertEquals("https://gitlab.example.com", manifest.path("gitlabUrl").asString())
        assertEquals(service.list().single().version, manifest.path("version").asString())
        assertEquals(listOf("WINDOWS_CODEX", "WINDOWS_CLAUDE"), service.list().single().platforms)
        assertNotNull(files["GSCode-Codex-설치하기.cmd"])
        assertEquals(listOf("GSCode-Codex-설치하기.cmd"), files.keys.filter { it.endsWith(".cmd") })
        assertTrue(files.getValue("GSCode-Codex-설치하기.cmd").toString(Charsets.UTF_8).contains("-Client codex"))
        assertFalse(files.containsKey("Install-GSCode.cmd"))
        assertFalse(files.containsKey("GSCode-Claude-설치하기.cmd"))
        assertFalse(files.containsKey("windows/GSCode.InstallUi.psm1"))
        assertEquals("codex", manifest.path("client").asString())
        assertFalse(manifest.path("includeDocker").asBoolean())
        for (name in listOf(
            "GSCode-Codex-설치하기.cmd",
            "windows/Run-Claude.ps1",
            "windows/GSCode.Claude.psm1",
        )) {
            assertNotNull(files[name])
        }
        assertNotNull(files["windows/Install-GSCode.ps1"])
        assertNotNull(files["windows/GSCode.Prerequisites.psm1"])
        assertNotNull(files["windows/GSCode.Desktop.psm1"])
        assertNotNull(files["windows/Open-Project.ps1"])
        assertNotNull(files["plugins/gscode/skills/gscode-plan/SKILL.md"])
        assertNotNull(files["plugins/gscode/mcp/choice-server.ps1"])
        for (descriptor in listOf("mcp.json", ".mcp.json")) {
            val choice = mapper.readTree(files.getValue("plugins/gscode/$descriptor")).path("mcpServers").path("gscode-choice")
            assertEquals("stdio", choice.path("type").asString())
            assertEquals("powershell.exe", choice.path("command").asString())
            assertTrue(choice.path("args").toString().contains("/mcp/choice-server.ps1"))
        }
        for (skill in listOf("gscode-plan", "gscode-deploy")) {
            for (client in listOf("claude", "codex")) {
                assertNotNull(files["plugins/gscode/skills/$skill/references/clients/$client.md"])
            }
        }
        assertNotNull(files["plugins/gscode/skills/gscode-plan/scripts/selection-ui.ps1"])
        assertNotNull(files["plugins/gscode/skills/gscode-plan/assets/selection-ui/index.html"])
        val selectionAssets = files.keys.filter { it.startsWith("plugins/gscode/skills/gscode-plan/assets/selection-ui/assets/") }
        assertTrue(selectionAssets.any { it.endsWith(".js") })
        assertTrue(selectionAssets.any { it.endsWith(".woff2") })
        assertEquals("gscode-start", mapper.readTree(files.getValue("plugins/.agents/plugins/marketplace.json")).path("name").asString())
        val managed = files.filterKeys { it.startsWith("windows/") || it.startsWith("plugins/") }
        assertEquals(managed.keys, manifest.path("files").propertyNames().toSet())
        managed.forEach { (path, content) ->
            assertEquals(PluginBundleService.sha256(content), manifest.path("files").path(path).asString(), path)
        }
        assertFalse(
            files.keys.any {
                it.contains("tests/") ||
                    it.contains(".env") ||
                    it.contains("__pycache__") ||
                    it.startsWith("/") ||
                    ".." in it
            },
        )
        assertTrue(files.values.none { it.toString(Charsets.UTF_8).contains("not-for-download-token") })
        assertTrue(bytes.contentEquals(service.download("gscode")), "같은 버전·설정의 묶음은 재현 가능해야 합니다.")
    }

    @Test
    fun bothClientsContainResolvableMarketplacesAndPluginDescriptors() {
        for (client in listOf("codex", "claude")) {
            val files = unzip(service().download("gscode", client))
            val codexMarket = mapper.readTree(files.getValue("plugins/.agents/plugins/marketplace.json"))
            val claudeMarket = mapper.readTree(files.getValue("plugins/.claude-plugin/marketplace.json"))
            val codexPlugin = codexMarket.path("plugins").get(0)
            val claudePlugin = claudeMarket.path("plugins").get(0)
            assertEquals("./gscode", codexPlugin.path("source").path("path").asString())
            assertEquals("./gscode", claudePlugin.path("source").asString())
            for (path in listOf("plugin.json", ".claude-plugin/plugin.json", "mcp.json", ".mcp.json")) {
                assertNotNull(mapper.readTree(files.getValue("plugins/gscode/$path")), "$client: $path")
            }
        }
    }

    @Test
    fun claudeAndDockerAreFixedInTheDownloadedBundle() {
        val service = service()
        val codex = service.download("gscode")
        val claude = service.download("gscode", "claude")
        val withDocker = service.download("gscode", "claude", true)
        assertFalse(codex.contentEquals(claude))
        assertFalse(claude.contentEquals(withDocker))
        val files = unzip(withDocker)
        assertNotNull(files["GSCode-Claude-설치하기.cmd"])
        assertEquals(listOf("GSCode-Claude-설치하기.cmd"), files.keys.filter { it.endsWith(".cmd") })
        assertTrue(files.getValue("GSCode-Claude-설치하기.cmd").toString(Charsets.UTF_8).contains("-Client claude"))
        assertFalse(files.containsKey("GSCode-Codex-설치하기.cmd"))
        assertFalse(files.containsKey("Install-GSCode.cmd"))
        assertFalse(files.containsKey("windows/GSCode.InstallUi.psm1"))
        val manifest = mapper.readTree(files.getValue("bundle.json"))
        assertEquals("claude", manifest.path("client").asString())
        assertTrue(manifest.path("includeDocker").asBoolean())
        assertTrue(withDocker.contentEquals(service.download("gscode", "claude", true)))
        assertFailsWith<BusinessException> { service.download("gscode", "other") }
    }

    @Test
    fun unknownPluginAndUnsafeServerSettingsAreRejected() {
        assertFailsWith<BusinessException> { service().download("other") }
        listOf("", "http://gitlab.example.com", "https://token@gitlab.example.com", "https://gitlab.example.com?token=x").forEach { url ->
            assertFailsWith<BusinessException> { service(url).download("gscode") }
        }
    }

    private fun service(gitlabUrl: String = "https://gitlab.example.com") =
        PluginBundleService(
            mapper,
            GitLabProperties(baseUrl = gitlabUrl, token = "not-for-download-token"),
            McpResourceProperties(resource = "https://api.example.com/mcp"),
            "https://portal.example.com",
        )

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> =
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            buildMap {
                while (true) {
                    val entry = zip.nextEntry ?: break
                    put(entry.name, zip.readAllBytes())
                }
            }
        }
}
