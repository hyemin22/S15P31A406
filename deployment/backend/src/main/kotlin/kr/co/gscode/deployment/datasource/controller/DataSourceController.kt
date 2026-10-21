package kr.co.gscode.deployment.datasource.controller

import jakarta.validation.Valid
import kr.co.gscode.deployment.datasource.dto.DataSourceRequest
import kr.co.gscode.deployment.datasource.dto.DataSourceResponse
import kr.co.gscode.deployment.datasource.service.DataSourceService
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpApi
import kr.co.gscode.deployment.mcp.McpExcluded
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/data-sources")
class DataSourceController(
    private val dataSourceService: DataSourceService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** DS-01 데이터 소스 목록. 프로젝트 등록·공개 요청 화면의 선택 목록입니다. */
    @McpApi(
        name = "list_data_sources",
        apiId = "DS-01",
        description = "관리자가 등록한 데이터 소스(Athena 테이블, 공용 PostgreSQL, 오브젝트 스토리지)와 세부 권한을 봅니다. 공개 요청에서 쓸 데이터를 고를 때 씁니다.",
        readOnly = true,
    )
    @GetMapping
    fun list(): ApiResponse<List<DataSourceResponse>> {
        currentMemberProvider.currentMemberId()
        return ApiResponse(dataSourceService.list())
    }
}

/** 관리자 전용 데이터 소스 관리입니다. local이 아닌 환경은 보안 설정에서도 관리자 경로를 관리자에게만 엽니다. */
@McpExcluded("관리자 전용 API입니다(DS-02~04). 현업자는 부를 수 없습니다.")
@RestController
@RequestMapping("/api/v1/admin/data-sources")
class AdminDataSourceController(
    private val dataSourceService: DataSourceService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** DS-02 데이터 소스 등록. 상세 조회 API가 없어 `Location` 헤더는 두지 않습니다. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @Valid @RequestBody request: DataSourceRequest,
    ): ApiResponse<DataSourceResponse> = ApiResponse(dataSourceService.create(currentMemberProvider.currentMemberId(), request))

    /** DS-03 데이터 소스 수정 */
    @PutMapping("/{dataSourceId}")
    fun update(
        @PathVariable dataSourceId: Long,
        @Valid @RequestBody request: DataSourceRequest,
    ): ApiResponse<DataSourceResponse> =
        ApiResponse(dataSourceService.update(currentMemberProvider.currentMemberId(), dataSourceId, request))

    /** DS-04 데이터 소스 삭제 */
    @DeleteMapping("/{dataSourceId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable dataSourceId: Long,
    ) = dataSourceService.delete(currentMemberProvider.currentMemberId(), dataSourceId)
}
