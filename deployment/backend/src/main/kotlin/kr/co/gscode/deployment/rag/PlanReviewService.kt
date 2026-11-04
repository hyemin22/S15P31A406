package kr.co.gscode.deployment.rag

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.rag.document.GovernanceDocumentParser
import kr.co.gscode.rag.review.PlanReviewer
import kr.co.gscode.rag.search.PolicySearcher
import kr.co.gscode.rag.store.RagRepository
import org.springframework.beans.factory.ObjectProvider
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service

/**
 * 기획서 보안 검토(RAG-05·06)와 관리자 검색(RAG-01)입니다(ADR 0044).
 * 검토는 LLM을 부르느라 오래 걸릴 수 있으므로 트랜잭션 밖에서 하고, 결과만 저장합니다. PLAN.md 원문은 저장하지 않습니다.
 */
@Service
class PlanReviewService(
    private val reviewers: ObjectProvider<PlanReviewer>,
    private val searchers: ObjectProvider<PolicySearcher>,
    private val ragRepositories: ObjectProvider<RagRepository>,
    private val reviews: PlanReviewRepository,
    private val members: MemberRepository,
) {
    fun review(
        memberId: Long,
        request: PlanReviewRequest,
    ): PlanReviewResponse {
        val reviewer = reviewers.ifAvailable ?: throw BusinessException(ErrorCode.RAG_NOT_READY)
        members.findByIdOrNull(memberId)?.takeIf { it.isActive } ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        val plan = checkNotNull(request.planMarkdown)
        if (plan.toByteArray().size > MAX_PLAN_BYTES) {
            throw BusinessException(
                ErrorCode.INVALID_REQUEST,
                listOf(ErrorResponse.FieldError("planMarkdown", "UTF-8 64KB 이하여야 합니다.")),
            )
        }
        val projectType = checkNotNull(request.projectType)
        val outcome = reviewer.review(plan, projectType)
        return reviews
            .insert(
                memberId = memberId,
                result = outcome.result,
                detail =
                    PlanReviewDetail(
                        projectType = projectType,
                        planHash = GovernanceDocumentParser.sha256(plan),
                        items = outcome.items.map(PlanReviewItem::of),
                        documentVersions = ragRepositories.getObject().documentVersions(),
                        llmAvailable = outcome.llmAvailable,
                    ),
            ).toResponse()
    }

    /** 요청자 본인과 관리자만 봅니다. 남의 검토는 없는 것처럼 ERR-RAG-04로 답합니다. */
    fun get(
        memberId: Long,
        reviewId: Long,
    ): PlanReviewResponse {
        if (reviewers.ifAvailable == null) throw BusinessException(ErrorCode.RAG_NOT_READY)
        val review = reviews.find(reviewId) ?: throw BusinessException(ErrorCode.PLAN_REVIEW_NOT_FOUND)
        if (review.memberId != memberId && members.findByIdOrNull(memberId)?.role != MemberRole.ADMIN) {
            throw BusinessException(ErrorCode.PLAN_REVIEW_NOT_FOUND)
        }
        return review.toResponse()
    }

    fun search(request: RagSearchRequest): RagSearchResponse {
        val searcher = searchers.ifAvailable ?: throw BusinessException(ErrorCode.RAG_NOT_READY)
        val threshold = searcher.similarityThreshold
        return RagSearchResponse(
            threshold = threshold,
            hits = searcher.searchUnfiltered(checkNotNull(request.query), request.limit).map { RagSearchHit.of(it, threshold) },
        )
    }

    private companion object {
        const val MAX_PLAN_BYTES = 64 * 1024
    }
}
