package kr.co.gscode.deployment.plugin

import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpExcluded
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@McpExcluded("사용자 PC에 설치·실행하는 파일과 지원 환경을 포털에서 내려받는 API입니다. AI 도구에서 설치 파일을 받아 실행하지 않습니다(GUIDE-04·05).")
@RestController
@RequestMapping("/api/v1/plugins")
class PluginController(
    private val bundles: PluginBundleService,
    private val member: CurrentMemberProvider,
) {
    @GetMapping
    fun list(): ApiResponse<List<PluginSummary>> {
        member.currentMemberId()
        return ApiResponse(bundles.list())
    }

    @GetMapping("/{pluginId}/download")
    fun download(
        @PathVariable pluginId: String,
        @RequestParam(defaultValue = "codex") client: String,
        @RequestParam(defaultValue = "false") includeDocker: Boolean,
        @RequestParam(defaultValue = "zip") format: String,
    ): ResponseEntity<ByteArray> {
        member.currentMemberId()
        if (format !in setOf("zip", "exe")) throw BusinessException(ErrorCode.INVALID_REQUEST)
        val bytes = if (format == "exe") bundles.downloadInstaller(pluginId) else bundles.download(pluginId, client, includeDocker)
        val tool = if (client == "claude") "Claude" else "Codex"
        return ResponseEntity
            .ok()
            .contentType(
                MediaType.parseMediaType(
                    if (format ==
                        "exe"
                    ) {
                        "application/vnd.microsoft.portable-executable"
                    } else {
                        "application/zip"
                    },
                ),
            ).header(
                HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition
                    .attachment()
                    .filename(if (format == "exe") "GSCode-Setup-${bundles.launcherVersion()}.exe" else "GSCode-Start-$tool-Windows.zip")
                    .build()
                    .toString(),
            ).header(HttpHeaders.CACHE_CONTROL, "no-store")
            .header("X-Content-SHA256", PluginBundleService.sha256(bytes))
            .body(bytes)
    }
}
