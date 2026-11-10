package kr.co.gscode.deployment.project.service

import kr.co.gscode.deployment.accessscope.AccessScopeType
import kr.co.gscode.deployment.accessscope.AppAccessScopeRepository
import kr.co.gscode.deployment.datasource.repository.DataSourceRepository
import kr.co.gscode.deployment.favorite.repository.AppFavoriteRepository
import kr.co.gscode.deployment.gitlab.GitLabClient
import kr.co.gscode.deployment.gitlab.GitLabProperties
import kr.co.gscode.deployment.global.config.ServiceAddressProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse
import kr.co.gscode.deployment.global.response.PageResponse
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppCategory
import kr.co.gscode.deployment.project.domain.AppStatus
import kr.co.gscode.deployment.project.domain.AppType
import kr.co.gscode.deployment.project.domain.DomainProblem
import kr.co.gscode.deployment.project.domain.ProjectNameRule
import kr.co.gscode.deployment.project.domain.ServiceDomainRule
import kr.co.gscode.deployment.project.domain.TemplateAppTypes
import kr.co.gscode.deployment.project.dto.AdminProjectResponse
import kr.co.gscode.deployment.project.dto.AdminProjectSort
import kr.co.gscode.deployment.project.dto.AppStage
import kr.co.gscode.deployment.project.dto.CreateProjectRequest
import kr.co.gscode.deployment.project.dto.DashboardProject
import kr.co.gscode.deployment.project.dto.DashboardResponse
import kr.co.gscode.deployment.project.dto.DomainCheckResponse
import kr.co.gscode.deployment.project.dto.DomainUnavailableReason
import kr.co.gscode.deployment.project.dto.ProjectDetailResponse
import kr.co.gscode.deployment.project.dto.ProjectSort
import kr.co.gscode.deployment.project.dto.ProjectSummaryResponse
import kr.co.gscode.deployment.project.dto.TransferProjectRequest
import kr.co.gscode.deployment.project.dto.UpdateProjectRequest
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.AppStopRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import kr.co.gscode.deployment.rollback.RollbackGuard
import kr.co.gscode.deployment.template.domain.Template
import kr.co.gscode.deployment.template.repository.TemplateRepository
import kr.co.gscode.deployment.thumbnail.ThumbnailCaptureProperties
import kr.co.gscode.deployment.thumbnail.ThumbnailService
import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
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
    private val publishRequestRepository: PublishRequestRepository,
    private val repositoryProvisioner: RepositoryProvisioner,
    private val gitLabClient: GitLabClient,
    private val gitLab: GitLabProperties,
    private val addresses: ServiceAddressProperties,
    private val accessCache: kr.co.gscode.deployment.global.config.AccessCacheNotifications,
    private val thumbnailService: ThumbnailService,
    private val favoriteRepository: AppFavoriteRepository,
    private val thumbnailCapture: ThumbnailCaptureProperties,
    private val appCleanupGuard: AppCleanupGuard,
    private val devAppDatabaseSettings: kr.co.gscode.deployment.deploy.service.DevAppDatabaseSettings,
    private val appStopRepository: AppStopRepository,
    private val deployManifestService: DeployManifestService,
    private val accessScopes: AppAccessScopeRepository,
    private val rollbackGuard: RollbackGuard,
    private val lifecycle: kr.co.gscode.deployment.appdb.AppLifecycleService,
    private val jdbc: org.springframework.jdbc.core.JdbcTemplate,
) {
    /**
     * PROJ-01 프로젝트 목록. [keyword]는 이름·도메인·설명에서 대소문자를 가리지 않고 찾습니다.
     * [statuses]를 비우면 폐기되지 않은 앱 전부를 보고, 폐기(DISPOSED)된 앱은 어떤 경우에도 보여 주지 않습니다.
     * 카드마다 [memberId]가 즐겨찾기했는지(`favorite`)와 공개 범위(`accessScope`)를 붙입니다.
     * 공개 범위 밖 앱은 담당 현업자·승인자·관리자가 아니면 보여 주지 않습니다(S15P31A406-424, [AppAccessScopeRepository.allowed]).
     */
    fun list(
        memberId: Long,
        keyword: String?,
        category: AppCategory?,
        statuses: Set<AppStatus>,
        sort: ProjectSort,
        page: Int,
        size: Int,
    ): PageResponse<ProjectSummaryResponse> {
        val wanted = statuses.ifEmpty { AppStatus.entries.toSet() } - AppStatus.DISPOSED
        if (wanted.isEmpty()) return PageResponse(emptyList(), page, 0)
        val order =
            when (sort) {
                ProjectSort.NAME -> Sort.by(Sort.Order.asc("name"), Sort.Order.asc("id"))
                ProjectSort.LATEST -> Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))
            }
        val result =
            appRepository.search(
                memberId = memberId,
                statuses = wanted,
                categories = category?.let(::setOf) ?: AppCategory.entries.toSet(),
                pattern = likePattern(keyword),
                pageable = PageRequest.of(page - 1, size, order),
            )
        return PageResponse(
            data = summaries(memberId, result.content),
            page = page,
            totalCount = result.totalElements,
        )
    }

    /**
     * PROJ-11 관리자 전체 앱 목록. 담당 현업자와 상관없이 폐기되지 않은 앱을 모두 보고, [keyword]는 이름·도메인·담당 현업자 이름에서 찾습니다.
     * [stage]는 대시보드(PROJ-08)와 같은 진행 단계로 거릅니다. 폐기(DISPOSED)된 앱은 상세·수정·삭제를 할 수 없어 보여 주지 않습니다.
     */
    fun adminList(
        memberId: Long,
        keyword: String?,
        stage: AppStage?,
        category: AppCategory?,
        sort: AdminProjectSort,
        page: Int,
        size: Int,
    ): PageResponse<AdminProjectResponse> {
        checkAdmin(memberId)
        val live = AppStatus.entries.toSet() - AppStatus.DISPOSED
        val stopped = setOf(AppStatus.STOPPED, AppStatus.ARCHIVED)
        // 단계는 앱 상태와 승인 대기 요청으로 정합니다(AppStage.of). 중지·보관은 승인 대기 요청이 있어도 중지입니다.
        val (statuses, pending) =
            when (stage) {
                null -> live to null
                AppStage.DEVELOPING -> setOf(AppStatus.DEVELOPING) to false
                AppStage.PENDING_REVIEW -> (live - stopped) to true
                AppStage.OPERATING -> setOf(AppStatus.OPERATING) to false
                AppStage.STOPPED -> stopped to null
            }
        val order =
            when (sort) {
                AdminProjectSort.UPDATED -> Sort.by(Sort.Order.desc("updatedAt"), Sort.Order.desc("id"))
                AdminProjectSort.NAME -> Sort.by(Sort.Order.asc("name"), Sort.Order.asc("id"))
            }
        val result =
            appRepository.searchForAdmin(
                statuses = statuses,
                categories = category?.let(::setOf) ?: AppCategory.entries.toSet(),
                onlyPending = pending == true,
                excludePending = pending == false,
                pattern = likePattern(keyword),
                pageable = PageRequest.of(page - 1, size, order),
            )
        val appIds = result.content.map { checkNotNull(it.id) }
        val pendingIds =
            if (appIds.isEmpty()) emptySet() else publishRequestRepository.findAppIdsByStatus(appIds, PublishRequestStatus.PENDING).toSet()
        return PageResponse(
            data = result.content.map { AdminProjectResponse.of(it, it.id in pendingIds, gitLab) },
            page = page,
            totalCount = result.totalElements,
        )
    }

    /**
     * PROJ-08 내 대시보드. 내가 담당한 폐기되지 않은 앱과 앱마다 가장 최근 공개 배포 요청을 함께 봅니다.
     * 화면이 새 앱을 만들 수 있는지 보이도록 내 프로젝트 상한도 함께 줍니다.
     */
    fun dashboard(memberId: Long): DashboardResponse =
        DashboardResponse.of(
            appRepository
                .findAllByOwnerIdAndStatusNotOrderByCreatedAtDescIdDesc(memberId, AppStatus.DISPOSED)
                .map { DashboardProject.of(it, publishRequestRepository.findFirstByAppIdOrderByIdDesc(checkNotNull(it.id)), addresses) },
            memberRepository.findByIdOrNull(memberId)?.projectLimit ?: Member.DEFAULT_PROJECT_LIMIT,
        )

    /**
     * PROJ-07은 목록과 같은 이름·설명·도메인 검색어를 쓰며, 같은 데이터 소스를 쓰는 앱으로 좁힐 수 있습니다.
     * 결과는 [memberId]가 지금 열 수 있는 앱(담당 앱, 공개 범위에 드는 운영 중인 앱)뿐입니다([AppRepository.findSimilarIds]).
     */
    fun similar(
        memberId: Long,
        keyword: String?,
        category: AppCategory?,
        dataSourceId: Long?,
        limit: Int,
    ): kr.co.gscode.deployment.project.dto.SimilarProjectsResponse {
        val found = appRepository.findSimilarIds(memberId, category?.name, dataSourceId, likePattern(keyword), limit + 1)
        val ids = found.take(limit)
        val apps =
            if (ids.isEmpty()) emptyMap() else appRepository.findAllWithOwnerByIdIn(ids).associateBy { checkNotNull(it.id) }
        return kr.co.gscode.deployment.project.dto.SimilarProjectsResponse(
            summaries(memberId, ids.mapNotNull(apps::get)),
            found.size > limit,
        )
    }

    /** 목록 카드에 앱마다 마지막으로 공개된(승인된) 일시와 [memberId]의 즐겨찾기 여부를 붙입니다. 쪽마다 한 번씩만 조회합니다. */
    private fun summaries(
        memberId: Long,
        apps: List<App>,
    ): List<ProjectSummaryResponse> {
        val appIds = apps.map { checkNotNull(it.id) }
        val lastPublishedAt =
            if (appIds.isEmpty()) {
                emptyMap()
            } else {
                publishRequestRepository
                    .findLatestClosedAtByStatus(appIds, PublishRequestStatus.APPROVED)
                    .associate { it.appId to it.closedAt }
            }
        val favorites = favoriteRepository.findFavoriteAppIds(memberId, appIds)
        val scopes = accessScopes.types(appIds)
        return apps.map {
            ProjectSummaryResponse.of(it, addresses, lastPublishedAt[it.id], it.id in favorites, scopes.getValue(checkNotNull(it.id)))
        }
    }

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
     * 프로젝트를 등록하고 GitLab 저장소를 만듭니다(ADR 0018). 요청 형식은 컨트롤러에서 검증을 마친 상태입니다.
     * 이름 잠금 후 회원 행을 잠그므로, 동시 요청에도 번호와 1인당 제한을 지킵니다.
     * 이름·도메인을 먼저 저장해 확인한 뒤 저장소를 만들고, 저장소를 만들지 못하면 등록도 되돌립니다.
     */
    @Transactional
    fun create(
        memberId: Long,
        request: CreateProjectRequest,
    ): ProjectDetailResponse {
        appRepository.lockNames()
        val owner =
            memberRepository.findByIdForUpdate(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        val template =
            templateRepository.findByIdOrNull(checkNotNull(request.templateId))?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.TEMPLATE_NOT_FOUND)
        val type = appTypeOf(template, request.type)
        val dataSourceIds = request.dataSourceIds.distinct()
        val dataSources = dataSourceRepository.findAllById(dataSourceIds)
        if (dataSources.size != dataSourceIds.size) throw BusinessException(ErrorCode.DATA_SOURCE_NOT_FOUND)

        if (appRepository.countByOwnerIdAndStatusNot(owner.id, AppStatus.DISPOSED) >= owner.projectLimit) {
            throw BusinessException(ErrorCode.PROJECT_LIMIT_EXCEEDED)
        }
        val domain = checkNotNull(request.domain)
        if (isDomainInUse(domain)) {
            throw BusinessException(ErrorCode.PROJECT_DOMAIN_DUPLICATED)
        }
        val name = ProjectNameRule.available(checkNotNull(request.name), ::isNameInUse)

        val app =
            App(
                name = name,
                domain = domain,
                type = type,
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
        saved.repoUrl = repositoryProvisioner.provision(saved).pathWithNamespace
        accessCache.appsChanged()
        return detail(saved, memberId)
    }

    fun get(
        memberId: Long,
        projectId: Long,
    ): ProjectDetailResponse =
        appRepository
            .findByIdOrNull(projectId)
            ?.takeUnless { it.isDisposed }
            ?.takeIf { accessScopes.allowed(projectId, memberId) }
            ?.let { detail(it, memberId) }
            ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)

    /**
     * PROJ-05 프로젝트 수정. 담당 현업자와 관리자가 이름·설명을 바꿉니다. 도메인은 서비스 주소라 바꾸지 않습니다.
     * 이름이 폐기되지 않은 다른 앱과 겹치면 ERR-PROJ-02이고, 앱 행을 잠가 같은 앱을 동시에 고쳐도 하나씩 반영합니다.
     */
    @Transactional
    fun update(
        memberId: Long,
        projectId: Long,
        request: UpdateProjectRequest,
    ): ProjectDetailResponse {
        appRepository.lockNames()
        val app = lockForOwnerOrAdmin(memberId, projectId)
        val name = checkNotNull(request.name).trim()
        if (name != app.name && isNameInUse(name)) {
            throw BusinessException(ErrorCode.PROJECT_NAME_DUPLICATED)
        }
        app.name = name
        app.description = request.description?.trim()?.ifEmpty { null }
        val saved =
            try {
                appRepository.saveAndFlush(app)
            } catch (e: DataIntegrityViolationException) {
                throw duplicateError(e)
            }
        return detail(saved, memberId)
    }

    /**
     * PROJ-09 프로젝트 삭제. 담당 현업자와 관리자가 앱을 폐기(DISPOSED)합니다. 최종 삭제(INT-12)와 같은 전용 자원(실행 자원, 앱 DB,
     * 이미지 저장소(ECR), GitLab 저장소, 백업·정적 파일)을 먼저 지우고(S15P31A406-350), 썸네일은 커밋한 뒤 지웁니다([ThumbnailService.discard]).
     * 이미지 저장소는 다른 앱이 같은 이미지를 쓰면 남깁니다(`AppPurgeResources.removeImages`, S15P31A406-520).
     * 지우다 실패하면 ERR-COMMON-07(502)과 함께 상태를 그대로 두므로 다시 요청하면 남은 자원부터 지웁니다.
     * 저장소를 남기려면 삭제 대신 이관(PROJ-10)합니다.
     * 승인 대기 요청은 앱 잠금 안에서 취소하고, 공개 DB 전환 중(PROMOTING)이면 ERR-PROJ-07(409)로 거절합니다.
     * 운영 관리 정리 작업이 진행 중이면 ERR-SVC-01(409)로 거절합니다([AppCleanupGuard.requireNoRunningOperation]).
     */
    @Transactional
    fun delete(
        memberId: Long,
        projectId: Long,
    ) {
        val app = lockForOwnerOrAdmin(memberId, projectId)
        appCleanupGuard.requireNoRunningOperation(app)
        if (publishRequestRepository.existsByAppIdAndStatus(projectId, PublishRequestStatus.PROMOTING)) {
            throw BusinessException(ErrorCode.PROJECT_UNDER_REVIEW)
        }
        rollbackGuard.requireNotRollingBack(projectId)
        lifecycle.purgeForProjectDeletion(app)
        thumbnailService.discard(app)
        app.dispose()
        jdbc.update(
            "INSERT INTO lifecycle_event(app_id,event_type,actor_id,detail) VALUES (?,'PURGED',?,?)",
            projectId,
            memberId,
            kr.co.gscode.deployment.appdb.PendingNamespaceCleanup.PROJECT_DELETION,
        )
        accessCache.appsChanged()
    }

    /**
     * PROJ-10 프로젝트 이관. 저장소만 그대로 두고 새 프로젝트로 옮깁니다. 이름·설명·분류·도메인·템플릿(배포 방식)을 새로 정할 수 있고,
     * 담당 현업자는 그대로입니다. 도메인을 바꾸는 유일한 방법입니다.
     *
     * 1. 이전 앱을 폐기해 이름·도메인을 비운 뒤 새 이름·도메인이 겹치는지 확인합니다(이전 앱의 이름·도메인은 그대로 다시 쓸 수 있음).
     * 2. 새 앱을 만들고 같은 저장소를 연결합니다. 저장소 주소는 바꾸지 않고, 저장소 이름만 새 도메인으로 바꿉니다.
     * 3. 이전 앱의 전용 자원을 프로젝트 삭제(PROJ-09)와 같이 지우고(실행 자원, 앱 DB·역할, 이미지 저장소(ECR), 백업·정적 파일 등, S15P31A406-526),
     *    썸네일을 지웁니다. 이전 앱의 데이터는 옮기지 않습니다. 공개된 앱이었다면 새 앱을 다시 공개할 때까지 서비스가 닫힙니다.
     *    새 앱은 확인용 배포 때 새 앱 ID의 이미지 저장소에 다시 빌드하므로 이전 저장소를 쓰지 않습니다(S15P31A406-520).
     *
     * 중간에 실패하면 ERR-COMMON-07(502)과 함께 DB를 되돌리므로 다시 요청하면 됩니다. 사용 데이터는 새 앱의 공개 요청에서 다시 고릅니다.
     */
    @Transactional
    fun transfer(
        memberId: Long,
        projectId: Long,
        request: TransferProjectRequest,
    ): ProjectDetailResponse {
        appRepository.lockNames()
        val source = lockForOwnerOrAdmin(memberId, projectId)
        appCleanupGuard.requireNoRunningOperation(source)
        if (publishRequestRepository.existsByAppIdAndStatusIn(projectId, PublishRequestStatus.IN_REVIEW)) {
            throw BusinessException(ErrorCode.PROJECT_UNDER_REVIEW)
        }
        rollbackGuard.requireNotRollingBack(projectId)
        val repoUrl = source.repoUrl ?: throw BusinessException(ErrorCode.REPO_NOT_LINKED)
        val template =
            templateRepository.findByIdOrNull(checkNotNull(request.templateId))?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.TEMPLATE_NOT_FOUND)
        val type = appTypeOf(template, request.type)

        // 썸네일은 앱 ID에 묶여 있어 옮기지 않습니다. 새 앱은 확인용 배포 뒤 자동 촬영되거나 다시 올립니다.
        thumbnailService.discard(source)
        source.dispose()
        appRepository.flush()
        val name = checkNotNull(request.name).trim()
        val domain = checkNotNull(request.domain)
        if (isNameInUse(name)) {
            throw BusinessException(ErrorCode.PROJECT_NAME_DUPLICATED)
        }
        if (isDomainInUse(domain)) throw BusinessException(ErrorCode.PROJECT_DOMAIN_DUPLICATED)

        val target =
            App(
                name = name,
                domain = domain,
                type = type,
                category = checkNotNull(request.category),
                description = request.description?.trim()?.ifEmpty { null },
                owner = source.owner,
                template = template,
            ).apply { this.repoUrl = repoUrl }
        val saved =
            try {
                appRepository.saveAndFlush(target)
            } catch (e: DataIntegrityViolationException) {
                throw duplicateError(e)
            }
        if (domain != source.domain) gitLabClient.renameProject(repoUrl, domain)
        // 이전 앱의 전용 자원은 프로젝트 삭제와 같이 모두 지운다(S15P31A406-526). 실행 자원·이미지만 지우면 앱 DB·역할·Pod Identity·
        // 데이터 권한·Jenkins Job·Namespace·중단 백업이 치울 경로 없이 남는다. 저장소는 새 앱이 같은 주소를 쓰므로 정리가 남긴다.
        lifecycle.purgeForProjectDeletion(source)
        jdbc.update(
            "INSERT INTO lifecycle_event(app_id,event_type,actor_id,detail) VALUES (?,'PURGED',?,?)",
            projectId,
            memberId,
            kr.co.gscode.deployment.appdb.PendingNamespaceCleanup.PROJECT_DELETION,
        )
        accessCache.appsChanged()
        return detail(saved, memberId)
    }

    /**
     * 등록(PROJ-04)·이관(PROJ-10)으로 만들 앱의 타입입니다. 템플릿이 정하므로([TemplateAppTypes]) 요청에 없으면 템플릿 값을 쓰고,
     * 있으면 템플릿과 같아야 합니다. `FE_ONLY`·`FE_BE_DB`는 지난 기록용이라 새로 만들지 않습니다(S15P31A406-340).
     * 어긋나면 빌드 검사(G-04)까지 가지 않고 ERR-COMMON-01로 바로 알립니다.
     */
    private fun appTypeOf(
        template: Template,
        requested: AppType?,
    ): AppType {
        when (requested) {
            AppType.FE_ONLY -> throw invalidType("FE_ONLY 앱은 새로 만들 수 없습니다. frontend 템플릿(STATIC_WEBSITE)이나 fullstack 템플릿(FE_BE)을 골라 주세요.")
            AppType.FE_BE_DB -> throw invalidType("FE_BE_DB 앱은 새로 만들 수 없습니다. 앱 DB가 필요해도 fullstack 템플릿(FE_BE)으로 만들어 주세요.")
            else -> {}
        }
        val expected =
            TemplateAppTypes.of(template.name)
                ?: throw BusinessException(
                    ErrorCode.INVALID_REQUEST,
                    listOf(ErrorResponse.FieldError("templateId", "이 템플릿으로는 프로젝트를 만들 수 없습니다. frontend나 fullstack 템플릿을 골라 주세요.")),
                )
        if (requested != null && requested != expected) {
            throw invalidType("${template.name} 템플릿은 ${expected.name} 앱만 만들 수 있습니다. type을 ${expected.name}로 보내거나 비워 주세요.")
        }
        return expected
    }

    private fun invalidType(reason: String) = BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError("type", reason)))

    /** 폐기되지 않은 앱 행을 잠그고, 담당 현업자나 관리자인지 확인합니다. */
    private fun lockForOwnerOrAdmin(
        memberId: Long,
        projectId: Long,
    ): App {
        val app = appRepository.findByIdForUpdate(projectId) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        val member =
            memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        if (app.owner.id != member.id && member.role != MemberRole.ADMIN) throw BusinessException(ErrorCode.FORBIDDEN)
        return app
    }

    /** 관리자 API는 보안 설정이 토큰 역할을 먼저 확인하고, 여기서 DB의 현재 역할을 한 번 더 확인합니다(local 프로필은 이것만 확인). */
    private fun checkAdmin(memberId: Long) {
        val member =
            memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        if (member.role != MemberRole.ADMIN) throw BusinessException(ErrorCode.FORBIDDEN)
    }

    /**
     * 앱마다 승인 대기 요청은 하나뿐입니다(uk_publish_request_app_pending). 마지막 심사 결과는 판정이 끝난 요청 중 가장 최근 것입니다.
     * 새로 만든 앱은 요청이 없으므로 찾지 않습니다. `favorite`는 [memberId]가 즐겨찾기했는지입니다.
     * 중단된 앱의 중단 정보(`stop`, S15P31A406-399)는 담당자와 관리자에게만 줍니다. 관리자가 적은 사유가 들어 있기 때문입니다.
     * 운영 중인 앱의 중지가 진행 중인지(`stopping`, S15P31A406-240)도 담당자와 관리자에게만 줍니다.
     * 일부 공개 대상(`accessScopeTargets`, S15P31A406-424)도 담당자와 관리자에게만 줍니다.
     */
    private fun detail(
        app: App,
        memberId: Long,
    ) = ProjectDetailResponse.of(
        app,
        app.id?.let { publishRequestRepository.findFirstByAppIdAndStatus(it, PublishRequestStatus.PENDING) },
        app.id?.let { publishRequestRepository.findFirstByAppIdAndStatusInOrderByIdDesc(it, REVIEWED_STATUSES) },
        addresses,
        gitLab,
        favorite = app.id?.let { it in favoriteRepository.findFavoriteAppIds(memberId, listOf(it)) } == true,
        thumbnailCaptureEnabled = thumbnailCapture.isEnabled,
        appDatabase = devAppDatabaseSettings.summary(app),
        stop =
            app.id
                ?.takeIf { app.status == AppStatus.STOPPED && isOwnerOrAdmin(app, memberId) }
                ?.let(appStopRepository::find)
                ?.copy(redeployed = isDevRunning(app)),
        stopping = app.status == AppStatus.OPERATING && isOwnerOrAdmin(app, memberId) && appCleanupGuard.isStopping(app),
        accessScope = app.id?.let(accessScopes::type) ?: AccessScopeType.COMPANY_WIDE,
        accessScopeTargets = app.id?.takeIf { isOwnerOrAdmin(app, memberId) }?.let(accessScopes::targets),
    )

    /** 배포 정의 저장소를 읽지 못하면 다시 배포하지 않은 것으로 봅니다. 상세는 그대로 보여 주고, 공개 요청이 다시 확인합니다. */
    private fun isDevRunning(app: App): Boolean = runCatching { deployManifestService.isDevRunning(app) }.getOrDefault(false)

    private fun isOwnerOrAdmin(
        app: App,
        memberId: Long,
    ): Boolean = app.owner.id == memberId || memberRepository.findByIdOrNull(memberId)?.role == MemberRole.ADMIN

    /** 비활성이 아닌 앱이 쓰거나, 복구할 수 있는 비활성 앱이 잡아 둔 이름인지 */
    private fun isNameInUse(name: String) =
        appRepository.existsByNameAndStatusNot(name, AppStatus.DISPOSED) || appRepository.existsRestorableByName(name)

    /** 비활성이 아닌 앱이 쓰거나, 복구할 수 있는 비활성 앱이 잡아 둔 도메인인지 */
    private fun isDomainInUse(domain: String) =
        appRepository.existsByDomainAndStatusNot(domain, AppStatus.DISPOSED) || appRepository.existsRestorableByDomain(domain)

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

    /** 검색어를 LIKE 패턴으로 바꿉니다. `%`·`_`도 글자 그대로 찾도록 `!`로 이스케이프합니다. 검색어가 없으면 모두 맞습니다. */
    private fun likePattern(keyword: String?): String {
        val trimmed = keyword?.trim()?.lowercase().orEmpty()
        if (trimmed.isEmpty()) return "%"
        return "%" + trimmed.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"
    }

    private companion object {
        /** 승인자가 판정한 공개 배포 요청의 상태입니다. 반려는 새로 생기지 않지만 지난 기록을 보여 주려고 넣고, 취소는 판정이 아니라 빼고 찾습니다. */
        val REVIEWED_STATUSES =
            listOf(
                PublishRequestStatus.APPROVED,
                PublishRequestStatus.CHANGE_REQUIRED,
                PublishRequestStatus.REJECTED,
                PublishRequestStatus.PROMOTING,
                PublishRequestStatus.PROMOTION_FAILED,
            )
    }
}
