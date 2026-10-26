package kr.co.gscode.deployment.datasource.service

import kr.co.gscode.deployment.datasource.domain.DataSource
import kr.co.gscode.deployment.datasource.domain.DataSourcePermission
import kr.co.gscode.deployment.datasource.domain.DataSourceTarget
import kr.co.gscode.deployment.datasource.dto.DataSourceRequest
import kr.co.gscode.deployment.datasource.dto.DataSourceResponse
import kr.co.gscode.deployment.datasource.repository.DataSourceRepository
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 데이터 소스를 관리합니다. 목록은 로그인한 누구나 보고(프로젝트 등록·공개 요청의 선택 목록), 등록·수정·삭제는 관리자만 합니다. */
@Service
@Transactional(readOnly = true)
class DataSourceService(
    private val dataSourceRepository: DataSourceRepository,
    private val memberRepository: MemberRepository,
) {
    /** DS-01 데이터 소스 목록. 종류, 표시명 순입니다. */
    fun list(): List<DataSourceResponse> = dataSourceRepository.findAllForList().map(DataSourceResponse::of)

    /**
     * DS-02 데이터 소스 등록. 같은 종류에 같은 테이블명·버킷이 있으면 ERR-DS-02입니다.
     * 테이블명 없는 공용 PostgreSQL(앱 전용 테이블)은 뜻이 모두 같아서 하나만 두고, 또 등록하면 ERR-DS-04입니다.
     */
    @Transactional
    fun create(
        memberId: Long,
        request: DataSourceRequest,
    ): DataSourceResponse {
        checkAdmin(memberId)
        val values = Values.of(request)
        dataSourceRepository.lockForKeyCheck()
        checkDuplicated(values, exceptId = null)

        val saved =
            dataSourceRepository.save(
                DataSource(values.target, values.key, values.permissions, values.displayName, values.description),
            )
        return DataSourceResponse.of(saved)
    }

    /**
     * DS-03 데이터 소스 수정. 모든 값을 새로 받은 값으로 바꿉니다.
     * 앱이 쓰고 있는 데이터 소스도 고칠 수 있습니다. 중복 확인은 등록과 같습니다(ERR-DS-02·04).
     */
    @Transactional
    fun update(
        memberId: Long,
        dataSourceId: Long,
        request: DataSourceRequest,
    ): DataSourceResponse {
        checkAdmin(memberId)
        val values = Values.of(request)
        val dataSource = findDataSource(dataSourceId)
        dataSourceRepository.lockForKeyCheck()
        checkDuplicated(values, exceptId = dataSourceId)

        dataSource.update(values.target, values.key, values.permissions, values.displayName, values.description)
        return DataSourceResponse.of(dataSource)
    }

    /**
     * DS-04 데이터 소스 삭제. 앱이나 공개 요청(끝난 요청 포함)이 쓰고 있으면 ERR-DS-03입니다.
     * 확인한 뒤에 다른 요청이 이 데이터 소스를 골라 먼저 저장했다면 외래 키 위반이 나므로, 그것도 ERR-DS-03으로 바꿉니다.
     */
    @Transactional
    fun delete(
        memberId: Long,
        dataSourceId: Long,
    ) {
        checkAdmin(memberId)
        val dataSource = findDataSource(dataSourceId)
        if (dataSourceRepository.isInUse(dataSourceId)) throw BusinessException(ErrorCode.DATA_SOURCE_IN_USE)

        try {
            dataSourceRepository.delete(dataSource)
            dataSourceRepository.flush()
        } catch (e: DataIntegrityViolationException) {
            throw BusinessException(ErrorCode.DATA_SOURCE_IN_USE)
        }
    }

    /** 같은 종류에 겹치는 데이터 소스가 있으면 거부합니다. 수정이면 [exceptId]로 자기 자신을 뺍니다. */
    private fun checkDuplicated(
        values: Values,
        exceptId: Long?,
    ) {
        val key = values.key
        if (key == null) {
            val exists =
                if (exceptId == null) {
                    dataSourceRepository.existsByTargetAndKeyIsNull(values.target)
                } else {
                    dataSourceRepository.existsByTargetAndKeyIsNullAndIdNot(values.target, exceptId)
                }
            if (exists) throw BusinessException(ErrorCode.PRIVATE_APP_TABLE_DATA_SOURCE_DUPLICATED)
        } else {
            val exists =
                if (exceptId == null) {
                    dataSourceRepository.existsByTargetAndKeyIgnoreCase(values.target, key)
                } else {
                    dataSourceRepository.existsByTargetAndKeyIgnoreCaseAndIdNot(values.target, key, exceptId)
                }
            if (exists) throw BusinessException(ErrorCode.DATA_SOURCE_KEY_DUPLICATED)
        }
    }

    private fun checkAdmin(memberId: Long) {
        val member =
            memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        if (member.role != MemberRole.ADMIN) throw BusinessException(ErrorCode.FORBIDDEN)
    }

    private fun findDataSource(dataSourceId: Long): DataSource =
        dataSourceRepository.findByIdOrNull(dataSourceId) ?: throw BusinessException(ErrorCode.DATA_SOURCE_NOT_REGISTERED)

    /** 요청 값을 다듬은 결과입니다. 앞뒤 공백을 지우고, 빈 테이블명·설명은 null로, 세부 권한은 중복 없이 정렬해 둡니다. */
    private data class Values(
        val target: DataSourceTarget,
        val key: String?,
        val permissions: List<DataSourcePermission>,
        val displayName: String,
        val description: String?,
    ) {
        companion object {
            fun of(request: DataSourceRequest): Values {
                val permissions = checkNotNull(request.permissions)
                if (permissions.any { it == null }) {
                    throw BusinessException(
                        ErrorCode.INVALID_REQUEST,
                        listOf(ErrorResponse.FieldError("permissions", "형식이 올바르지 않습니다.")),
                    )
                }
                return Values(
                    target = checkNotNull(request.target),
                    key = request.key?.trim()?.ifEmpty { null },
                    permissions = permissions.filterNotNull().distinct().sorted(),
                    displayName = checkNotNull(request.displayName).trim(),
                    description = request.description?.trim()?.ifEmpty { null },
                )
            }
        }
    }
}
