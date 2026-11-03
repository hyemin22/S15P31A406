package kr.co.gscode.deployment.plugin

import kr.co.gscode.deployment.gitlab.GitLabProperties
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.mcp.McpResourceProperties
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.core.io.ClassPathResource
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LauncherInstallerTest {
    @TempDir
    lateinit var directory: Path

    private val mapper = JsonMapper.builder().build()

    private fun service(
        path: String = directory.resolve("GSCode-Setup.exe").toString(),
        store: LauncherInstallerStore? = null,
    ) = PluginBundleService(
        mapper,
        GitLabProperties(baseUrl = "https://gitlab.example.com"),
        McpResourceProperties(resource = "https://portal.example.com/mcp"),
        "https://portal.example.com",
        path,
        store,
    )

    private fun writeFixture(changes: Map<String, String> = emptyMap()): ByteArray {
        // 형식·메타데이터 검사 전용 fixture이며 실제 설치기로 실행하지 않는다.
        val bytes =
            ByteArray(128).apply {
                this[0] = 0x4d
                this[1] = 0x5a
            }
        val summary = service().list().single()
        val metadata =
            mapOf(
                "portalUrl" to "https://portal.example.com",
                "mcpUrl" to "https://portal.example.com/mcp",
                "gitlabUrl" to "https://gitlab.example.com",
                "launcherVersion" to summary.launcherVersion,
                "pluginVersion" to summary.version,
                "sourceSha256" to
                    PluginBundleService.sha256(ClassPathResource("launcher/gscode-start.zip").inputStream.use { it.readAllBytes() }),
                "sha256" to PluginBundleService.sha256(bytes),
            ) + changes
        Files.write(directory.resolve("GSCode-Setup.exe"), bytes)
        Files.write(directory.resolve("GSCode-Setup.json"), mapper.writeValueAsBytes(metadata))
        return bytes
    }

    @Test
    fun servesVerifiedS3ArtifactWhenLocalPathIsNotConfigured() {
        val bytes = writeFixture()
        val metadata = Files.readAllBytes(directory.resolve("GSCode-Setup.json"))
        val store =
            LauncherInstallerStore { version, hash ->
                assertEquals(service().launcherVersion(), version)
                assertEquals(mapper.readTree(metadata).path("sourceSha256").asString(), hash)
                LauncherArtifact(metadata, bytes)
            }
        assertContentEquals(bytes, service("", store).downloadInstaller("gscode"))
        val damaged = LauncherInstallerStore { _, _ -> LauncherArtifact(metadata, ByteArray(128)) }
        assertEquals(
            ErrorCode.PLUGIN_BUNDLE_UNAVAILABLE,
            assertFailsWith<BusinessException> { service("", damaged).downloadInstaller("gscode") }.errorCode,
        )
    }

    @Test
    fun servesOnlyArtifactMatchingVersionsEndpointsAndChecksum() {
        val bytes = writeFixture()
        assertContentEquals(bytes, service().downloadInstaller("gscode"))
        assertEquals("/api/v1/plugins/gscode/download?format=exe", service().list().single().installerDownloadPath)
        assertEquals(ErrorCode.PLUGIN_NOT_FOUND, assertFailsWith<BusinessException> { service().downloadInstaller("missing") }.errorCode)
    }

    @Test
    fun controllerReturnsExeHeadersAndKeepsLegacyZip() {
        val bytes = writeFixture()
        val mvc = MockMvcBuilders.standaloneSetup(PluginController(service(), CurrentMemberProvider { 1L })).build()
        val response =
            mvc
                .get("/api/v1/plugins/gscode/download?format=exe")
                .andExpect {
                    status { isOk() }
                    header { string(HttpHeaders.CONTENT_TYPE, "application/vnd.microsoft.portable-executable") }
                    header {
                        string(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"GSCode-Setup-${service().launcherVersion()}.exe\"")
                    }
                    header { string(HttpHeaders.CACHE_CONTROL, "no-store") }
                    header { string("X-Content-SHA256", PluginBundleService.sha256(bytes)) }
                }.andReturn()
                .response
        assertContentEquals(bytes, response.contentAsByteArray)
        mvc.get("/api/v1/plugins/gscode/download").andExpect {
            status { isOk() }
            header { string(HttpHeaders.CONTENT_TYPE, "application/zip") }
        }
    }

    @Test
    fun missingOrDamagedInstallerIsUnavailable() {
        assertEquals(
            ErrorCode.PLUGIN_BUNDLE_UNAVAILABLE,
            assertFailsWith<BusinessException> { service("").downloadInstaller("gscode") }.errorCode,
        )
        writeFixture()
        Files.write(directory.resolve("GSCode-Setup.exe"), byteArrayOf(0x50, 0x4b))
        assertEquals(
            ErrorCode.PLUGIN_BUNDLE_UNAVAILABLE,
            assertFailsWith<BusinessException> { service().downloadInstaller("gscode") }.errorCode,
        )
    }

    @Test
    fun refusesStaleOrDifferentEnvironmentArtifacts() {
        for (field in listOf("portalUrl", "mcpUrl", "gitlabUrl", "launcherVersion", "pluginVersion", "sourceSha256", "sha256")) {
            writeFixture(mapOf(field to "mismatch"))
            assertEquals(
                ErrorCode.PLUGIN_BUNDLE_UNAVAILABLE,
                assertFailsWith<BusinessException> {
                    service().downloadInstaller("gscode")
                }.errorCode,
                field,
            )
        }
    }
}
