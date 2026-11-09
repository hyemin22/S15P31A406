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
                this[60] = 64
                this[64] = 80
                this[65] = 69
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
        val mvc =
            MockMvcBuilders
                .standaloneSetup(
                    PluginController(
                        service(),
                        CurrentMemberProvider {
                            1L
                        },
                        LauncherDownloadTickets("fixture-download-key-32-characters-long"),
                    ),
                ).build()
        val response =
            mvc
                .get("/api/v1/plugins/gscode/download?format=exe")
                .andExpect {
                    status { isOk() }
                    header { string(HttpHeaders.CONTENT_TYPE, "application/vnd.microsoft.portable-executable") }
                    header {
                        exists(HttpHeaders.CONTENT_DISPOSITION)
                    }
                    header { string(HttpHeaders.CACHE_CONTROL, "no-store") }
                    header { string("X-Content-SHA256", PluginBundleService.sha256(bytes)) }
                }.andReturn()
                .response
        assertContentEquals(bytes, response.contentAsByteArray)
        kotlin.test.assertTrue(
            response
                .getHeader(
                    HttpHeaders.CONTENT_DISPOSITION,
                )?.startsWith("attachment; filename=\"GSCode-Setup-${service().launcherVersion()}--") ==
                true,
        )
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

    @Test
    fun immutableStoreIsLoadedOnceAndCallersCannotModifyCachedBytes() {
        val bytes = writeFixture()
        val metadata = Files.readAllBytes(directory.resolve("GSCode-Setup.json"))
        val calls =
            java.util.concurrent.atomic
                .AtomicInteger()
        val expected = bytes.copyOf()
        val cached =
            service(
                "",
                LauncherInstallerStore { _, _ ->
                    calls.incrementAndGet()
                    LauncherArtifact(metadata, bytes)
                },
            )
        val pool =
            java.util.concurrent.Executors
                .newFixedThreadPool(4)
        try {
            val results = pool.invokeAll((1..8).map { java.util.concurrent.Callable { cached.installer("gscode") } }).map { it.get() }
            assertEquals(1, calls.get())
            assertEquals(1, results.count { !it.cacheHit })
            results.first().executable[0] = 0
            val again = cached.installer("gscode")
            assertEquals(true, again.cacheHit)
            assertContentEquals(expected, again.executable)
            println(
                "installer fixture cache: coldLoadMs=${results.single {
                    !it.cacheHit
                }.loadMillis}, verifyMs=${results.single { !it.cacheHit }.validationMillis}, storeLoads=${calls.get()}",
            )
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun failedLoadsCanBeRetriedAndZipOrFakeMzIsNeverCachedAsExe() {
        val bytes = writeFixture()
        val metadata = Files.readAllBytes(directory.resolve("GSCode-Setup.json"))
        var valid = false
        var calls = 0
        val cached =
            service(
                "",
                LauncherInstallerStore {
                    _,
                    _,
                    ->
                    calls++
                    LauncherArtifact(metadata, if (valid) bytes else ByteArray(128))
                },
            )
        assertFailsWith<BusinessException> { cached.installer("gscode") }
        valid = true
        assertContentEquals(bytes, cached.installer("gscode").executable)
        cached.installer("gscode")
        assertEquals(2, calls)
        for (bad in listOf(
            byteArrayOf(80, 75),
            ByteArray(128).also {
                it[0] = 77
                it[1] = 90
            },
        )) {
            val badMeta = mapper.readTree(metadata) as tools.jackson.databind.node.ObjectNode
            badMeta.put("sha256", PluginBundleService.sha256(bad))
            val rejected = service("", LauncherInstallerStore { _, _ -> LauncherArtifact(mapper.writeValueAsBytes(badMeta), bad) })
            assertFailsWith<BusinessException> { rejected.installer("gscode") }
        }
    }
}
