package kr.co.gscode.deployment.plugin

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@IntegrationTest
class PluginApiTest(
    @Autowired private val mvc: MockMvc,
) {
    @Test
    fun authenticatedDownloadReturnsZipAndChecksum() {
        mvc.get("/api/v1/plugins").andExpect { status { isUnauthorized() } }
        mvc.get("/api/v1/plugins/gscode/download").andExpect { status { isUnauthorized() } }
        mvc.get("/api/v1/plugins/gscode/download?format=exe").andExpect { status { isUnauthorized() } }
        mvc.get("/api/v1/plugins") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1)) }.andExpect {
            status { isOk() }
            jsonPath("$.data[0].pluginId") { value("gscode") }
            jsonPath("$.data[0].platforms[0]") { value("WINDOWS_CODEX") }
            jsonPath("$.data[0].platforms[1]") { value("WINDOWS_CLAUDE") }
        }
        val response =
            mvc
                .get("/api/v1/plugins/gscode/download") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1)) }
                .andExpect {
                    status { isOk() }
                    header { string(HttpHeaders.CONTENT_TYPE, "application/zip") }
                    header { string(HttpHeaders.CACHE_CONTROL, "no-store") }
                }.andReturn()
                .response
        val artifacts =
            java.nio.file.Path
                .of("build/test-artifacts")
        java.nio.file.Files
            .createDirectories(artifacts)
        java.nio.file.Files
            .write(artifacts.resolve("GSCode-Start-Windows.zip"), response.contentAsByteArray)
        assertTrue(response.getHeader(HttpHeaders.CONTENT_DISPOSITION).orEmpty().contains("GSCode-Start-Codex-Windows.zip"))
        assertEquals(PluginBundleService.sha256(response.contentAsByteArray), response.getHeader("X-Content-SHA256"))
        for (client in listOf("codex", "claude")) {
            val tool = if (client == "claude") "Claude" else "Codex"
            val download =
                mvc
                    .get("/api/v1/plugins/gscode/download?client=$client&includeDocker=true") {
                        header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1))
                    }.andExpect {
                        status { isOk() }
                        header { string(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"GSCode-Start-$tool-Windows.zip\"") }
                    }.andReturn()
                    .response
            java.nio.file.Files
                .write(artifacts.resolve("GSCode-Start-$tool-Windows.zip"), download.contentAsByteArray)
        }
        mvc
            .get(
                "/api/v1/plugins/gscode/download?client=other",
            ) { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1)) }
            .andExpect {
                status { isBadRequest() }
            }
        mvc
            .get("/api/v1/plugins/gscode/download?client=claude&includeDocker=bad") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1))
            }.andExpect {
                status { isBadRequest() }
            }
        mvc.get("/api/v1/plugins/missing/download") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1)) }.andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-PLUGIN-01") }
        }
        mvc
            .get(
                "/api/v1/plugins/gscode/download?format=other",
            ) { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1)) }
            .andExpect {
                status { isBadRequest() }
            }
        mvc.get("/api/v1/plugins/gscode/download?format=exe") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1)) }.andExpect {
            status { isServiceUnavailable() }
            jsonPath("$.error.code") { value("ERR-PLUGIN-02") }
        }
    }
}
