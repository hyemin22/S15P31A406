package kr.co.gscode.deployment.datasource.service

import kr.co.gscode.deployment.datalake.DataLakeService
import kr.co.gscode.deployment.datasource.domain.DataSchemaFormat
import kr.co.gscode.deployment.datasource.domain.DataSchemas
import kr.co.gscode.deployment.datasource.domain.DataSource
import kr.co.gscode.deployment.datasource.domain.DataSourcePermission
import kr.co.gscode.deployment.datasource.domain.DataSourceTarget
import kr.co.gscode.deployment.datasource.dto.DataSourceDetailResponse
import kr.co.gscode.deployment.datasource.dto.DataSourceRequest
import kr.co.gscode.deployment.datasource.dto.DataSourceResponse
import kr.co.gscode.deployment.datasource.repository.DataSourceRepository
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.shareddata.SharedDataService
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
    private val sharedDataService: SharedDataService,
    private val dataLakeService: DataLakeService,
) {
    /** DS-01 데이터 소스 목록. 종류, 표시명 순입니다. 데이터 모양 원문은 빼고 형식만 담습니다. */
    fun list(): List<DataSourceResponse> = dataSourceRepository.findAllForList().map(DataSourceResponse::of)

    /** DS-05 데이터 소스 상세. 목록과 같이 로그인한 누구나 보며, 데이터 모양 원문을 함께 돌려줍니다. */
    fun get(dataSourceId: Long): DataSourceDetailResponse = DataSourceDetailResponse.of(findDataSource(dataSourceId))

    /**
     * DS-02 데이터 소스 등록. 같은 종류에 같은 테이블명·버킷이 있으면 ERR-DS-02입니다.
     * 테이블명 없는 공용 PostgreSQL(앱 전용 DB)은 뜻이 모두 같아서 하나만 두고, 또 등록하면 ERR-DS-04입니다.
     * 테이블명이 있는 공용 PostgreSQL은 읽기 권한만 받고, 공용 데이터 DB에 그 테이블이 있어야 합니다([checkSharedData]).
     * Athena 테이블은 읽기 권한만 받고, 기능이 켜져 있으면 Athena 테이블·오브젝트 스토리지가 회사 데이터 버킷 안이어야 합니다([checkDataLake]).
     */
    @Transactional
    fun create(
        memberId: Long,
        request: DataSourceRequest,
    ): DataSourceDetailResponse {
        checkAdmin(memberId)
        val values = Values.of(request)
        checkSharedData(values)
        checkDataLake(values)
        dataSourceRepository.lockForKeyCheck()
        checkDuplicated(values, exceptId = null)

        val saved =
            dataSourceRepository.save(
                DataSource(
                    values.target,
                    values.key,
                    values.permissions,
                    values.displayName,
                    values.description,
                    values.dataSchema,
                    values.dataSchemaFormat,
                ),
            )
        return DataSourceDetailResponse.of(saved)
    }

    /**
     * DS-03 데이터 소스 수정. 모든 값을 새로 받은 값으로 바꿉니다.
     * 앱이 쓰고 있는 데이터 소스도 고칠 수 있습니다. 중복·테이블 확인은 등록과 같습니다(ERR-DS-02·04).
     * 공용 데이터 테이블의 이름을 바꾸면 그 데이터 소스를 승인받은 앱의 실제 DB 권한도 주기 정리에서 바뀝니다(ADR 0041).
     */
    @Transactional
    fun update(
        memberId: Long,
        dataSourceId: Long,
        request: DataSourceRequest,
    ): DataSourceDetailResponse {
        checkAdmin(memberId)
        val values = Values.of(request)
        val dataSource = findDataSource(dataSourceId)
        checkSharedData(values)
        checkDataLake(values)
        dataSourceRepository.lockForKeyCheck()
        checkDuplicated(values, exceptId = dataSourceId)

        dataSource.update(
            values.target,
            values.key,
            values.permissions,
            values.displayName,
            values.description,
            values.dataSchema,
            values.dataSchemaFormat,
        )
        return DataSourceDetailResponse.of(dataSource)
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

    /**
     * 테이블명이 있는 공용 PostgreSQL(앱 전용 DB 권한 없음)은 공용 데이터 DB의 테이블입니다([ADR 0041](docs/wiki/02-architecture/adr/0041-shared-data-database.md)).
     * 공용 데이터 DB는 읽기 전용이라 세부 권한은 「읽기」만 받고(`error.fields`의 `permissions`), 기능이 켜져 있으면 스키마 `public`에
     * 그 테이블이 있어야 합니다(`error.fields`의 `key`). 둘 다 400입니다.
     */
    private fun checkSharedData(values: Values) {
        val key = values.key ?: return
        if (values.target != DataSourceTarget.SHARED_RDBMS || DataSourcePermission.PRIVATE_APP_TABLE in values.permissions) return
        if (values.permissions.toSet() != SharedDataService.ALLOWED_PERMISSIONS) {
            throw BusinessException(
                ErrorCode.INVALID_REQUEST,
                listOf(ErrorResponse.FieldError("permissions", "공용 데이터 DB는 읽기 전용이라 세부 권한은 읽기만 고를 수 있습니다.")),
            )
        }
        if (sharedDataService.tableExists(key) != false) return
        throw BusinessException(
            ErrorCode.INVALID_REQUEST,
            listOf(ErrorResponse.FieldError("key", "공용 데이터 DB에 없는 테이블입니다. 스키마 public의 테이블 이름을 그대로 적어 주세요.")),
        )
    }

    /**
     * Athena 테이블·오브젝트 스토리지([ADR 0043](docs/wiki/02-architecture/adr/0043-athena-s3-pod-identity-session-policy.md))의 확인입니다.
     * Athena 테이블은 읽기 전용이라 세부 권한은 「읽기」만 받고(`permissions`), 기능이 켜져 있으면 Glue에 있는 테이블이고 데이터가
     * 회사 데이터 버킷 안이어야 하며, 오브젝트 스토리지는 그 버킷이어야 합니다(`key`). 모두 400입니다.
     */
    private fun checkDataLake(values: Values) {
        val (field, reason) = dataLakeService.registrationProblem(values.target, values.key, values.permissions) ?: return
        throw BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError(field, reason)))
    }

    private fun checkAdmin(memberId: Long) {
        val member =
            memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        if (member.role != MemberRole.ADMIN) throw BusinessException(ErrorCode.FORBIDDEN)
    }

    private fun findDataSource(dataSourceId: Long): DataSource =
        dataSourceRepository.findByIdOrNull(dataSourceId) ?: throw BusinessException(ErrorCode.DATA_SOURCE_NOT_REGISTERED)

    /**
     * 요청 값을 다듬은 결과입니다. 앞뒤 공백을 지우고, 빈 테이블명·설명·데이터 모양은 null로, 세부 권한은 중복 없이 정렬해 둡니다.
     * 데이터 모양 형식을 고르지 않았으면 원문으로 판별합니다(검증은 DataSchemaValidator가 먼저 했습니다).
     */
    private data class Values(
        val target: DataSourceTarget,
        val key: String?,
        val permissions: List<DataSourcePermission>,
        val displayName: String,
        val description: String?,
        val dataSchema: String?,
        val dataSchemaFormat: DataSchemaFormat?,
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
                val dataSchema = request.dataSchema?.trim()?.ifEmpty { null }
                return Values(
                    target = checkNotNull(request.target),
                    key = request.key?.trim()?.ifEmpty { null },
                    permissions = permissions.filterNotNull().distinct().sorted(),
                    displayName = checkNotNull(request.displayName).trim(),
                    description = request.description?.trim()?.ifEmpty { null },
                    dataSchema = dataSchema,
                    dataSchemaFormat = dataSchema?.let { request.dataSchemaFormat ?: DataSchemas.detect(it) },
                )
            }
        }
    }
}
