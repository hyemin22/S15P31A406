package kr.co.gscode.deployment.appdb

import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import kr.co.gscode.deployment.mcp.McpExcluded
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** 운영 관리 서비스 토큰으로만 부르는 앱 Lifecycle 내부 API. */
@RestController
@RequestMapping("/internal/v1/projects/{projectId}")
@McpExcluded("운영 관리가 서비스 토큰으로 부르는 데이터 백업·복구·삭제 내부 API입니다.")
class AppLifecycleController(
    private val lifecycle: AppLifecycleService,
) {
    /** 중단 사전 점검. 실행을 멈추기 전에 중단 백업이 공개 주소가 쓰는 DB를 담는지 본다. 아무것도 바꾸지 않는다. */
    @PostMapping("/stop-precheck")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun precheckStop(
        @PathVariable projectId: Long,
        @RequestHeader("X-Operation-Id") operationId: Long,
    ) = lifecycle.precheckStop(projectId, operationId)

    /** 실제 실행 정지와 쓰기 차단 확인. 아직 반영되지 않았으면 재시도한다. */
    @PostMapping("/quiesce")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun quiesce(
        @PathVariable projectId: Long,
        @RequestHeader("X-Operation-Id") operationId: Long,
    ) = lifecycle.quiesce(projectId, operationId)

    /** 백업 검증 뒤 앱 DB 삭제. */
    @PostMapping("/database/delete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable projectId: Long,
        @RequestHeader("X-Operation-Id") operationId: Long,
        @Valid @RequestBody request: BackupRequest,
    ) = lifecycle.deleteDatabases(projectId, request.backupKey, operationId)

    /** 원래 DB 이름·역할·접속 수단 복구. */
    @PostMapping("/database/restore")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun restore(
        @PathVariable projectId: Long,
        @RequestHeader("X-Operation-Id") operationId: Long,
        @Valid @RequestBody request: RestoreRequest,
    ) = lifecycle.restore(projectId, requireNotNull(request.backupKey), operationId)

    /** 앱 전용 리소스 영구 삭제. */
    @DeleteMapping("/purge")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun purge(
        @PathVariable projectId: Long,
        @RequestHeader("X-Operation-Id") operationId: Long,
    ) = lifecycle.purge(projectId, operationId)

    /** 값은 DB 제공 모듈에서 앱 경계를 확인한다. */
    data class BackupRequest(
        val backupKey: String? = null,
    )

    /** 복구는 백업 키가 필수다. */
    data class RestoreRequest(
        @field:NotBlank val backupKey: String? = null,
    )
}
