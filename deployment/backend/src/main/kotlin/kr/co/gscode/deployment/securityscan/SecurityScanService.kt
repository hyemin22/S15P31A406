package kr.co.gscode.deployment.securityscan

import kr.co.gscode.deployment.gitlab.GitLabProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.jenkins.JenkinsClient
import kr.co.gscode.deployment.jenkins.SecurityScanTrigger
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.domain.AppType
import kr.co.gscode.deployment.publish.domain.PublishRequest
import kr.co.gscode.deployment.publish.domain.TrivyResult
import kr.co.gscode.deployment.publish.domain.TrivyStatus
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import kr.co.gscode.deployment.publish.service.ReleaseCommitService
import kr.co.gscode.deployment.rag.PublishSecurityCheck
import org.slf4j.LoggerFactory
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

/**
 * 공개 요청 보안 검사(Trivy)를 실행하고 결과를 받습니다([ADR 0047](docs/wiki/02-architecture/adr/0047-app-build-lint-trivy-and-publish-review-results.md) 결정 2·4).
 *
 * 1. 공개 요청(DEP-02)은 `trivy_result`를 비운 채(검사 중) 저장합니다.
 * 2. 요청이 커밋된 뒤 [dispatch]가 새 `SCAN_ID`로 Jenkins 보안 검사 Job을 실행합니다. 실행하지 못하면 요청은 그대로 두고 `ERROR`로 남깁니다.
 * 3. Job이 결과를 HOOK-05로 보내면 [receive]가 기록합니다. 먼저 온 결과가 남고, 이미 결과가 있으면 바꾸지 않습니다.
 *    `scanId`는 로그·추적에만 쓰고 거르지 않습니다. 결과가 오지 않으면 검사 중으로 남고 승인자가 다시 검사합니다.
 *
 * 승인(APR-03)은 결과가 나온 뒤에만 받고([requireReviewResults]), 승인자는 「보안 검사 다시 하기」([rescan], APR-06)로 다시 검사합니다.
 * 이 결정 전에 만들어진 심사 중 요청도 결과가 비어 있어 검사 중으로 보이므로, 같은 방법으로 결과를 받은 뒤 승인합니다.
 */
@Service
class SecurityScanService(
    private val publishRequestRepository: PublishRequestRepository,
    private val memberRepository: MemberRepository,
    private val releaseCommitService: ReleaseCommitService,
    private val publishSecurityCheck: PublishSecurityCheck,
    private val jenkinsClient: JenkinsClient,
    private val gitLab: GitLabProperties,
    private val properties: SecurityScanProperties,
    transactionManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val reads = TransactionTemplate(transactionManager).apply { isReadOnly = true }
    private val writes = TransactionTemplate(transactionManager)

    /**
     * 승인할 수 없는 까닭입니다. Trivy 결과가 `PASS`·`WARN`이고, RAG가 켜져 있으면 RAG 결과도 있을 때 null입니다.
     * Trivy가 `FAIL`(실패 기준 해당)이면 승인할 수 없습니다. 빠진 결과를 먼저 알리도록 RAG 결과가 없는 것을 `FAIL`보다 앞에 둡니다.
     * RAG 결과가 `FAIL`인 것은 막지 않습니다(승인자가 근거를 보고 판단, ADR 0047 결정 2).
     */
    fun approvalBlock(request: PublishRequest): ApprovalBlock? {
        val trivy = request.trivyResult
        return when {
            trivy == null -> ApprovalBlock.TRIVY_RUNNING
            !trivy.hasResult -> ApprovalBlock.TRIVY_ERROR
            publishSecurityCheck.isEnabled && request.ragResult == null -> ApprovalBlock.RAG_MISSING
            trivy.status == TrivyStatus.FAIL -> ApprovalBlock.TRIVY_FAIL
            else -> null
        }
    }

    /**
     * APR-03. 결과가 나오기 전이거나 검사하지 못했으면 ERR-APR-03(409), Trivy가 실패 기준에 해당하면 ERR-APR-05(409)입니다.
     * 보완 요청(APR-04)은 막지 않습니다.
     */
    fun requireReviewResults(request: PublishRequest) {
        val block = approvalBlock(request) ?: return
        log.info("보안 검사 결과로 승인하지 않습니다. publishRequestId={} block={}", request.id, block)
        throw BusinessException(
            if (block == ApprovalBlock.TRIVY_FAIL) ErrorCode.SECURITY_SCAN_FAILED else ErrorCode.SECURITY_REVIEW_NOT_READY,
        )
    }

    /**
     * 공개 요청이 커밋된 뒤 검사 중(결과 없음)인 요청의 Job을 새 `SCAN_ID`로 실행합니다. 공개 요청 응답을 막지 않도록 예외를 던지지 않고,
     * Job을 실행하지 못하면(Jenkins 호출 실패, 커밋·저장소를 찾지 못함) `ERROR`와 이유를 남깁니다.
     */
    fun dispatch(publishRequestId: Long) {
        val target =
            try {
                reads.execute { dispatchTarget(publishRequestId) }
            } catch (e: RuntimeException) {
                log.warn("보안 검사를 준비하지 못했습니다. publishRequestId={}", publishRequestId, e)
                DispatchTarget.Failure("보안 검사를 시작하지 못했습니다.")
            } ?: return
        when (target) {
            is DispatchTarget.Failure -> fail(publishRequestId, target.reason)
            is DispatchTarget.Ready ->
                try {
                    jenkinsClient.triggerSecurityScan(properties.job, target.trigger)
                    log.info("보안 검사를 요청했습니다. publishRequestId={} scanId={}", publishRequestId, target.trigger.scanId)
                } catch (e: RuntimeException) {
                    log.warn("보안 검사 Job을 실행하지 못했습니다. publishRequestId={} scanId={}", publishRequestId, target.trigger.scanId, e)
                    fail(publishRequestId, "보안 검사를 시작하지 못했습니다(Job 실행 실패).")
                }
        }
    }

    /**
     * APR-06 보안 검사 다시 하기. 승인자·관리자가 심사 중인 요청의 빠진 결과를 다시 받습니다.
     *
     * - Trivy 결과가 없거나(검사 중, 결과가 오지 않은 경우) `ERROR`면 결과를 비우고(검사 중) Job을 새 `SCAN_ID`로 다시 실행합니다.
     *   검사 중에 다시 요청하면 Job이 하나 더 돌고 먼저 온 결과가 남습니다. Jenkins를 부르지 못하면 `ERROR`를 돌려줍니다.
     * - RAG가 켜져 있는데 RAG 결과가 없는 요청(ADR 0047 전이나 RAG를 켜기 전의 요청)은 기획서를 다시 판정해 남깁니다. 판정하지 못하면
     *   공개 요청(DEP-02)과 같은 오류(ERR-RAG-04·06 등)로 거절하고 아무것도 바꾸지 않습니다.
     * - 다시 받을 결과가 없으면(Trivy 결과 `PASS`·`WARN`·`FAIL`이 있고 RAG 결과도 있거나 RAG가 꺼짐) ERR-APR-04(409),
     *   끝난 요청이면 ERR-APR-01(409)입니다.
     */
    fun rescan(
        memberId: Long,
        publishRequestId: Long,
    ): SecurityScanStartedResponse {
        val target =
            checkNotNull(
                reads.execute {
                    requireReviewer(memberId)
                    val request = requireRescannable(publishRequestRepository.findByIdOrNull(publishRequestId))
                    RescanTarget(checkNotNull(request.app.id), request.imageName, needsRag(request))
                },
            )
        // 기획서 판정은 LLM을 부르느라 오래 걸리므로 트랜잭션 밖에서 합니다.
        val rag = if (target.needsRag) publishSecurityCheck.recheck(target.projectId, target.imageName) else null
        writes.executeWithoutResult {
            val request = requireRescannable(publishRequestRepository.findByIdForUpdate(publishRequestId))
            if (rag != null && request.ragResult == null) request.recordRagResult(rag)
            if (needsTrivy(request)) request.restartSecurityScan()
        }
        log.info("승인자가 보안 검사를 다시 요청했습니다. publishRequestId={} memberId={}", publishRequestId, memberId)
        dispatch(publishRequestId)
        return checkNotNull(
            reads.execute {
                val request = checkNotNull(publishRequestRepository.findByIdOrNull(publishRequestId))
                SecurityScanStartedResponse(publishRequestId, request.trivyResult, request.ragResult)
            },
        )
    }

    /**
     * HOOK-05 보안 검사 결과를 기록합니다. 먼저 온 결과가 남습니다. 공개 요청이 없거나 이미 결과가 있으면 바꾸지 않고 받습니다
     * (Jenkins가 다시 보내지 않게). 요청 행을 잠그고 바꾸므로 다시 검사하기와 겹쳐도 하나만 반영됩니다.
     */
    fun receive(body: SecurityScanWebhookRequest) {
        val publishRequestId = checkNotNull(body.publishRequestId)
        val scanId = checkNotNull(body.scanId)
        val result = checkNotNull(body.result)
        val status = checkNotNull(result.status)
        writes.executeWithoutResult {
            val request = publishRequestRepository.findByIdForUpdate(publishRequestId)
            if (request == null) {
                log.info("보안 검사 결과의 공개 요청이 없어 버립니다. publishRequestId={} scanId={}", publishRequestId, scanId)
                return@executeWithoutResult
            }
            val recorded =
                request.recordSecurityScan(
                    TrivyResult(
                        status = status,
                        scanId = scanId,
                        scannedAt = result.scannedAt,
                        trivyVersion = result.trivyVersion,
                        dbUpdatedAt = result.dbUpdatedAt,
                        summary = result.summary,
                        findings = result.findings.take(TrivyResult.MAX_FINDINGS),
                        buildUrl = result.buildUrl,
                        error = result.error?.take(MAX_ERROR_LENGTH),
                    ),
                )
            if (recorded) {
                log.info("보안 검사 결과를 받았습니다. publishRequestId={} scanId={} status={}", publishRequestId, scanId, status)
            } else {
                log.info("이미 보안 검사 결과가 있어 버립니다. publishRequestId={} scanId={}", publishRequestId, scanId)
            }
        }
    }

    private fun dispatchTarget(publishRequestId: Long): DispatchTarget? {
        val request = publishRequestRepository.findByIdOrNull(publishRequestId) ?: return null
        if (request.trivyResult != null || !request.isPending) return null
        val app = request.app
        val repoPath = app.repoUrl ?: return DispatchTarget.Failure("앱 저장소가 연결되지 않아 검사를 시작하지 못했습니다.")
        if (gitLab.baseUrl.isBlank()) {
            log.error("GitLab 주소(GITLAB_BASE_URL)가 없어 보안 검사의 Clone 주소를 만들 수 없습니다.")
            return DispatchTarget.Failure("저장소 주소를 만들 수 없어 검사를 시작하지 못했습니다.")
        }
        // RAG가 PLAN.md를 읽은 커밋이 공개할 이미지를 빌드한 커밋입니다. RAG가 꺼져 있으면 배포 기록에서 찾습니다.
        val commit =
            request.ragResult?.commitSha ?: releaseCommitService.builtCommit(app, request.imageName)
                ?: return DispatchTarget.Failure("공개할 버전을 빌드한 커밋을 찾지 못해 검사를 시작하지 못했습니다.")
        return DispatchTarget.Ready(
            SecurityScanTrigger(
                publishRequestId = publishRequestId,
                projectId = checkNotNull(app.id),
                scanId = newScanId(),
                imageName = request.imageName,
                appKind = if (app.type == AppType.STATIC_WEBSITE) "static" else "container",
                repoUrl = "${gitLab.baseUrl.trimEnd('/')}/$repoPath.git",
                gitRef = commit,
            ),
        )
    }

    /** 검사를 시작하지 못했으면 `ERROR`와 [reason]을 남깁니다. 그사이 결과가 왔으면 그대로 둡니다. */
    private fun fail(
        publishRequestId: Long,
        reason: String,
    ) {
        writes.executeWithoutResult {
            publishRequestRepository.findByIdForUpdate(publishRequestId)?.recordSecurityScan(TrivyResult(TrivyStatus.ERROR, error = reason))
        }
    }

    private fun requireReviewer(memberId: Long) {
        val member =
            memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        if (member.role != MemberRole.REVIEWER && member.role != MemberRole.ADMIN) throw BusinessException(ErrorCode.FORBIDDEN)
    }

    private fun requireRescannable(request: PublishRequest?): PublishRequest {
        if (request == null) throw BusinessException(ErrorCode.DEPLOYMENT_NOT_FOUND)
        if (!request.isPending) throw BusinessException(ErrorCode.APPROVAL_ALREADY_DECIDED)
        if (!needsTrivy(request) && !needsRag(request)) throw BusinessException(ErrorCode.SECURITY_SCAN_ALREADY_DONE)
        return request
    }

    private fun needsTrivy(request: PublishRequest) = request.trivyResult?.hasResult != true

    private fun needsRag(request: PublishRequest) = publishSecurityCheck.isEnabled && request.ragResult == null

    private sealed interface DispatchTarget {
        data class Ready(
            val trigger: SecurityScanTrigger,
        ) : DispatchTarget

        data class Failure(
            val reason: String,
        ) : DispatchTarget
    }

    private data class RescanTarget(
        val projectId: Long,
        val imageName: String,
        val needsRag: Boolean,
    )

    private companion object {
        const val MAX_ERROR_LENGTH = 2000

        /** Jenkins `SCAN_ID` 형식(소문자 16진수 32자리)의 새 검사 ID입니다. */
        fun newScanId(): String = UUID.randomUUID().toString().replace("-", "")
    }
}
