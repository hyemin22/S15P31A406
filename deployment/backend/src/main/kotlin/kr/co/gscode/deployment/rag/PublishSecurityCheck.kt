package kr.co.gscode.deployment.rag

import kr.co.gscode.deployment.gitlab.GitLabClient
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse
import kr.co.gscode.deployment.project.domain.AppType
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import kr.co.gscode.deployment.publish.service.ReleaseCommitService
import kr.co.gscode.rag.review.FeatureResult
import kr.co.gscode.rag.review.PlanReviewUnavailableException
import kr.co.gscode.rag.review.PlanReviewer
import kr.co.gscode.rag.review.Verdict
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * 공개 요청(DEP-02)을 저장하기 전에 공개할 버전의 기획서(PLAN.md)를 보안 검사합니다(ADR 0044 결정 1·2).
 *
 * - RAG가 꺼져 있으면 검사하지 않습니다.
 * - 공개 요청 규칙에 어긋나는 요청(남의 앱, 확인용 버전이 아닌 이미지, 이미 심사 중)은 검사하지 않고 공개 요청 검증이 거절하게 둡니다. LLM을 헛되이 부르지 않기 위해서입니다.
 * - 공개할 이미지를 빌드한 커밋을 배포 기록에서 찾고(ERR-DEP-11), 그 커밋의 `PLAN.md`를 GitLab에서 읽습니다(없으면 ERR-RAG-04).
 * - 결과가 FAIL이면 ERR-RAG-05로 거절하고, FAIL인 기능의 설명·수정 제안·근거를 `error.fields`에 담습니다.
 * - LLM이 없거나 실패·시간 초과로 판정하지 못하면 ERR-RAG-06(503)으로 거절합니다. 판정 없이 심사로 넘기지 않습니다.
 *
 * 검사는 LLM을 부르느라 오래 걸리므로 트랜잭션과 앱 행 잠금 밖에서 합니다. 검사한 뒤 확인용 배포를 다시 했으면 공개 요청 검증이
 * 이미지가 다르다고 거절하므로(ERR-DEP-09), 검사한 버전과 심사받는 버전은 같습니다. 플랫폼은 PLAN.md 원문과 검사 결과를 저장하지 않습니다.
 */
@Component
class PublishSecurityCheck(
    private val properties: RagProperties,
    private val reviewers: ObjectProvider<PlanReviewer>,
    private val appRepository: AppRepository,
    private val publishRequestRepository: PublishRequestRepository,
    private val releaseCommitService: ReleaseCommitService,
    private val gitLabClient: GitLabClient,
    transactionManager: PlatformTransactionManager,
) {
    private val readOnly = TransactionTemplate(transactionManager).apply { isReadOnly = true }

    fun check(
        memberId: Long,
        projectId: Long,
        imageName: String,
    ) {
        if (!properties.enabled) return
        val target = readOnly.execute { findTarget(memberId, projectId, imageName) } ?: return
        val reviewer = reviewers.ifAvailable ?: throw BusinessException(ErrorCode.RAG_NOT_READY)
        val plan =
            gitLabClient.readFile(target.repoPath, target.commit, PLAN_PATH) ?: throw BusinessException(ErrorCode.PUBLISH_PLAN_NOT_FOUND)
        if (plan.toByteArray().size > MAX_PLAN_BYTES) {
            throw BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError(PLAN_PATH, "UTF-8 64KB 이하여야 합니다.")))
        }
        val outcome =
            try {
                reviewer.review(plan, target.projectType)
            } catch (e: PlanReviewUnavailableException) {
                log.warn("공개 요청 보안 검사를 하지 못했습니다. projectId={} reason={}", projectId, e.reason)
                throw BusinessException(ErrorCode.SECURITY_CHECK_UNAVAILABLE)
            }
        if (outcome.result == Verdict.FAIL) {
            throw BusinessException(
                ErrorCode.SECURITY_CHECK_FAILED,
                outcome.items.filter { it.verdict == Verdict.FAIL }.map(::toFieldError),
            )
        }
    }

    private fun findTarget(
        memberId: Long,
        projectId: Long,
        imageName: String,
    ): Target? {
        val app = appRepository.findByIdOrNull(projectId) ?: return null
        if (app.owner.id != memberId || app.developImageName != imageName) return null
        if (publishRequestRepository.existsByAppIdAndStatusIn(projectId, PublishRequestStatus.IN_REVIEW)) return null
        val repoPath = app.repoUrl ?: throw BusinessException(ErrorCode.REPO_NOT_LINKED)
        val commit = releaseCommitService.builtCommit(app, imageName) ?: throw BusinessException(ErrorCode.RELEASE_COMMITS_NOT_FOUND)
        return Target(repoPath, commit, if (app.type == AppType.STATIC_WEBSITE) "frontend" else "fullstack")
    }

    /** `field`는 기능 이름, `reason`은 설명·수정 제안·근거 문서입니다. 현업자와 AI 도구가 그대로 읽고 기획·코드를 고칩니다. */
    private fun toFieldError(item: FeatureResult): ErrorResponse.FieldError {
        val reason =
            buildString {
                append(item.finding)
                item.suggestion?.let { append(" 수정 제안: ").append(it) }
                if (item.citations.isNotEmpty()) {
                    append(" 근거: ").append(item.citations.joinToString(", ") { "${it.documentTitle} ${it.heading} (${it.source})" })
                }
            }
        return ErrorResponse.FieldError(item.featureName, reason)
    }

    private data class Target(
        val repoPath: String,
        val commit: String,
        val projectType: String,
    )

    private companion object {
        const val PLAN_PATH = "PLAN.md"
        const val MAX_PLAN_BYTES = 64 * 1024
        val log = LoggerFactory.getLogger(PublishSecurityCheck::class.java)
    }
}
