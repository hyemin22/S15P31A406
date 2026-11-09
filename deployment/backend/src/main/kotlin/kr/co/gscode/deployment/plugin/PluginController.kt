package kr.co.gscode.deployment.plugin

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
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
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@McpExcluded("사용자 PC에 설치·실행하는 파일과 지원 환경을 포털에서 내려받는 API입니다. AI 도구에서 설치 파일을 받아 실행하지 않습니다(GUIDE-04·05).")
@RestController
@RequestMapping("/api/v1/plugins")
class PluginController(
    private val bundles: PluginBundleService,
    private val member: CurrentMemberProvider,
    private val tickets: LauncherDownloadTickets,
) {
    @PostMapping("/{pluginId}/download-tickets")
    fun createDownloadTicket(
        @PathVariable pluginId: String,
    ): ResponseEntity<ApiResponse<InstallerDownloadTicket>> {
        val memberId = member.currentMemberId()
        val installer = bundles.installer(pluginId)
        return ResponseEntity
            .ok()
            .header(
                HttpHeaders.CACHE_CONTROL,
                "no-store",
            ).header("Server-Timing", installer.serverTiming())
            .body(ApiResponse(tickets.issue(installer, memberId)))
    }

    @PostMapping("/gscode/installer", consumes = [MediaType.APPLICATION_FORM_URLENCODED_VALUE])
    fun installer(
        @RequestParam ticket: String,
        response: HttpServletResponse,
        request: HttpServletRequest,
    ): ResponseEntity<ByteArray> {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store")
        response.setHeader("Referrer-Policy", "no-referrer")
        response.setHeader("X-Content-Type-Options", "nosniff")
        if (request.queryString != null) throw BusinessException(ErrorCode.INVALID_REQUEST)
        val grant = tickets.verify(ticket)
        val installer = bundles.installer("gscode")
        if (!grant.matches(installer)) throw BusinessException(ErrorCode.PLUGIN_DOWNLOAD_TICKET_INVALID)
        return installerResponse(installer, tickets.filename(installer, grant.identityTicket))
    }

    private fun installerResponse(
        installer: InstallerDownload,
        filename: String = installer.filename,
    ): ResponseEntity<ByteArray> =
        ResponseEntity
            .ok()
            .contentType(MediaType.parseMediaType("application/vnd.microsoft.portable-executable"))
            .contentLength(installer.executable.size.toLong())
            .header(
                HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition
                    .attachment()
                    .filename(filename)
                    .build()
                    .toString(),
            ).header(HttpHeaders.CACHE_CONTROL, "no-store")
            .header("X-Content-Type-Options", "nosniff")
            .header("X-Content-SHA256", installer.sha256)
            .header("Server-Timing", installer.serverTiming())
            .body(installer.executable)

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
        val memberId = member.currentMemberId()
        if (format !in setOf("zip", "exe")) throw BusinessException(ErrorCode.INVALID_REQUEST)
        if (format == "exe") {
            val installer = bundles.installer(pluginId)
            return installerResponse(installer, tickets.filename(installer, tickets.issueIdentity(memberId, installer.sha256)))
        }
        val bytes = bundles.download(pluginId, client, includeDocker)
        val tool = if (client == "claude") "Claude" else "Codex"
        return ResponseEntity
            .ok()
            .contentType(MediaType.parseMediaType("application/zip"))
            .header(
                HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition
                    .attachment()
                    .filename("GSCode-Start-$tool-Windows.zip")
                    .build()
                    .toString(),
            ).header(HttpHeaders.CACHE_CONTROL, "no-store")
            .header("X-Content-SHA256", PluginBundleService.sha256(bytes))
            .body(bytes)
    }
}
