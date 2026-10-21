package kr.co.gscode.deployment.project.service

import kr.co.gscode.deployment.datasource.repository.DataSourceRepository
import kr.co.gscode.deployment.global.config.ServiceAddressProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppStatus
import kr.co.gscode.deployment.project.domain.DomainProblem
import kr.co.gscode.deployment.project.domain.ServiceDomainRule
import kr.co.gscode.deployment.project.dto.CreateProjectRequest
import kr.co.gscode.deployment.project.dto.DomainCheckResponse
import kr.co.gscode.deployment.project.dto.DomainUnavailableReason
import kr.co.gscode.deployment.project.dto.ProjectDetailResponse
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.template.repository.TemplateRepository
import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional(readOnly = true)
class ProjectService(
    private val appRepository: AppRepository,
    private val memberRepository: MemberRepository,
    private val templateRepository: TemplateRepository,
    private val dataSourceRepository: DataSourceRepository,
    private val addresses: ServiceAddressProperties,
    private val accessCache: kr.co.gscode.deployment.global.config.AccessCacheNotifications,
) {
    fun checkDomain(domain: String): DomainCheckResponse {
        val reason =
            when (ServiceDomainRule.check(domain)) {
                DomainProblem.INVALID_FORMAT -> return DomainCheckResponse.invalidFormat(domain)
                DomainProblem.RESERVED -> DomainUnavailableReason.RESERVED
                null -> DomainUnavailableReason.DUPLICATED.takeIf { isDomainInUse(domain) }
            }
        return DomainCheckResponse(
            domain = domain,
            available = reason == null,
            reason = reason,
            serviceUrl = addresses.serviceUrl(domain),
            devServiceUrl = addresses.devServiceUrl(domain),
        )
    }

    /**
     * 프로젝트를 등록합니다. 요청 형식은 컨트롤러에서 검증을 마친 상태입니다.
     * 회원 행을 잠근 뒤 개수를 세므로, 같은 회원이 동시에 등록해도 1인당 제한을 넘지 않습니다.
     */
    @Transactional
    fun create(
        memberId: Long,
        request: CreateProjectRequest,
    ): ProjectDetailResponse {
        val owner =
            memberRepository.findByIdForUpdate(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        val template =
            templateRepository.findByIdOrNull(checkNotNull(request.templateId))?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.TEMPLATE_NOT_FOUND)
        val dataSourceIds = request.dataSourceIds.distinct()
        val dataSources = dataSourceRepository.findAllById(dataSourceIds)
        if (dataSources.size != dataSourceIds.size) throw BusinessException(ErrorCode.DATA_SOURCE_NOT_FOUND)

        if (appRepository.countByOwnerIdAndStatusNot(owner.id, AppStatus.DISPOSED) >= MAX_PROJECTS_PER_OWNER) {
            throw BusinessException(ErrorCode.PROJECT_LIMIT_EXCEEDED)
        }
        val name = checkNotNull(request.name).trim()
        val domain = checkNotNull(request.domain)
        if (appRepository.existsByNameAndStatusNot(name, AppStatus.DISPOSED)) {
            throw BusinessException(ErrorCode.PROJECT_NAME_DUPLICATED)
        }
        if (isDomainInUse(domain)) {
            throw BusinessException(ErrorCode.PROJECT_DOMAIN_DUPLICATED)
        }

        val app =
            App(
                name = name,
                domain = domain,
                type = checkNotNull(request.type),
                category = checkNotNull(request.category),
                description = request.description,
                owner = owner,
                template = template,
            )
        dataSources.forEach(app::addDataSource)
        val saved =
            try {
                appRepository.saveAndFlush(app)
            } catch (e: DataIntegrityViolationException) {
                throw duplicateError(e)
            }
        accessCache.appsChanged()
        return ProjectDetailResponse.of(saved, addresses)
    }

    fun get(projectId: Long): ProjectDetailResponse =
        appRepository.findByIdOrNull(projectId)?.let { ProjectDetailResponse.of(it, addresses) }
            ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)

    private fun isDomainInUse(domain: String) = appRepository.existsByDomainAndStatusNot(domain, AppStatus.DISPOSED)

    /**
     * 먼저 확인한 뒤 다른 요청이 같은 이름·도메인을 먼저 저장한 경우, DB의 UNIQUE 제약 위반을 409로 바꿉니다.
     * 그 사이 관리자가 고른 데이터 소스를 삭제했다면 외래 키 위반이 나므로 ERR-PROJ-05로 바꿉니다.
     */
    private fun duplicateError(e: DataIntegrityViolationException): Exception {
        val constraint =
            generateSequence<Throwable>(e) { it.cause }
                .filterIsInstance<ConstraintViolationException>()
                .firstOrNull()
                ?.constraintName
        return when (constraint) {
            "uk_app_name" -> BusinessException(ErrorCode.PROJECT_NAME_DUPLICATED)
            "uk_app_domain" -> BusinessException(ErrorCode.PROJECT_DOMAIN_DUPLICATED)
            "fk_app_ds_ds" -> BusinessException(ErrorCode.DATA_SOURCE_NOT_FOUND)
            else -> e
        }
    }

    private companion object {
        const val MAX_PROJECTS_PER_OWNER = 5
    }
}
