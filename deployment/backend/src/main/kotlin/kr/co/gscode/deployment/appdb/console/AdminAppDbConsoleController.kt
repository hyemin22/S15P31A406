package kr.co.gscode.deployment.appdb.console

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.config.ClientIpResolver
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.global.response.PageResponse
import kr.co.gscode.deployment.mcp.McpExcluded
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * 관리자 SQL 콘솔(SQL-02)과 공간 정리(ADB-03)입니다([ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 10·13절, S15P31A406-349).
 * 운영 관리 서비스 상세 「앱 DB」가 부릅니다. 운영 관리 주소의 `/api/v1/admin/projects`는 Gateway가 배포 플랫폼 백엔드로 보내므로(S15P31A406-306),
 * 화면이 같이 쓰는 상태·스키마·실행 기록(ADB-01·02, SQL-03)도 이 경로 아래에 같은 응답으로 둡니다.
 * 모두 관리자만 부르고 그 환경의 관리 계정(`<env>-admin`)으로 직접 로그인합니다.
 */
@McpExcluded(
    "관리자 전용 API입니다(SQL-02, ADB-03). 관리 계정은 그 앱 DB의 모든 권한을 가지고, SQL 결과에 개인정보가 들어갈 수 있어 AI 대화(외부 모델)로 내보내지 않습니다(ADR 0035 10절).",
)
@RestController
@RequestMapping("/api/v1/admin/projects/{projectId}/database")
class AdminAppDbConsoleController(
    private val consoleService: AppDbConsoleService,
    private val currentMemberProvider: CurrentMemberProvider,
    private val clientIpResolver: ClientIpResolver,
) {
    /** ADB-01의 관리자 경로 */
    @GetMapping
    fun status(
        @PathVariable projectId: Long,
    ): ApiResponse<AppDatabaseResponse> =
        ApiResponse(consoleService.status(currentMemberProvider.currentMemberId(), projectId, AppDbConsole.ADMIN))

    /** ADB-02의 관리자 경로 */
    @GetMapping("/{env}/tables")
    fun tables(
        @PathVariable projectId: Long,
        @PathVariable @Schema(description = "dev(테스트 DB) 또는 prod(공개 DB)", allowableValues = ["dev", "prod"]) env: String,
    ): ApiResponse<AppDatabaseTablesResponse> =
        ApiResponse(consoleService.tables(currentMemberProvider.currentMemberId(), projectId, parseEnv(env), AppDbConsole.ADMIN))

    /** SQL-02 관리자 SQL 실행(관리 계정, 문장 60초) */
    @PostMapping("/{env}/query")
    fun query(
        @PathVariable projectId: Long,
        @PathVariable env: String,
        @Valid @RequestBody request: AppSqlQueryRequest,
        httpRequest: HttpServletRequest,
    ): ApiResponse<AppSqlQueryResponse> =
        ApiResponse(
            consoleService.execute(
                currentMemberProvider.currentMemberId(),
                projectId,
                parseEnv(env),
                request,
                clientIpResolver.resolve(httpRequest),
                AppDbConsole.ADMIN,
            ),
        )

    /** ADB-03 공간 정리(테이블 하나에 `VACUUM FULL`) */
    @PostMapping("/{env}/vacuum")
    fun vacuum(
        @PathVariable projectId: Long,
        @PathVariable env: String,
        @Valid @RequestBody request: AppDbVacuumRequest,
        httpRequest: HttpServletRequest,
    ): ApiResponse<AppDbVacuumResponse> =
        ApiResponse(
            consoleService.vacuum(
                currentMemberProvider.currentMemberId(),
                projectId,
                parseEnv(env),
                request,
                clientIpResolver.resolve(httpRequest),
            ),
        )

    /** SQL-03의 관리자 경로 */
    @GetMapping("/query-logs")
    fun queryLogs(
        @PathVariable projectId: Long,
        @RequestParam(required = false) env: String?,
        @RequestParam(defaultValue = "1") @Min(1, message = "1 이상이어야 합니다.") page: Int,
        @RequestParam(defaultValue = "20") @Min(1, message = "1 이상이어야 합니다.") @Max(100, message = "100 이하여야 합니다.") size: Int,
    ): PageResponse<AppSqlAuditResponse> =
        consoleService.auditLogs(currentMemberProvider.currentMemberId(), projectId, env?.let(::parseEnv), page, size, AppDbConsole.ADMIN)
}
