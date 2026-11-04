package kr.co.gscode.deployment.rag

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.rag.review.Verdict
import org.springframework.stereotype.Component

/**
 * 프로젝트 등록(PROJ-04)이 기획서 보안 검토를 확인합니다(ADR 0044 결정 2). 등록 트랜잭션 안에서 부릅니다.
 *
 * - RAG가 꺼져 있으면 확인하지 않습니다.
 * - `planReviewId`가 없으면 [RagProperties.planReviewRequired]일 때만 ERR-RAG-07로 거절합니다.
 * - 있으면 행을 잠그고, 요청자 본인의 검토인지(아니면 ERR-RAG-04), FAIL이 아닌지(ERR-RAG-05), 아직 쓰지 않았는지(ERR-RAG-06) 확인합니다.
 *
 * 플랫폼은 PLAN.md 원문을 저장하지 않으므로 검토한 기획서와 만드는 앱이 같은지는 확인하지 않습니다. 실수를 막는 장치이며 보안 경계가 아닙니다.
 */
@Component
class PlanReviewGate(
    private val properties: RagProperties,
    private val reviews: PlanReviewRepository,
) {
    /** 등록에 쓸 검토 ID를 돌려줍니다. 확인하지 않거나 검토가 없으면 null입니다. */
    fun claim(
        memberId: Long,
        planReviewId: Long?,
    ): Long? {
        if (!properties.enabled) return null
        if (planReviewId == null) {
            if (properties.planReviewRequired) throw BusinessException(ErrorCode.PLAN_REVIEW_REQUIRED)
            return null
        }
        val review =
            reviews.findForUpdate(planReviewId)?.takeIf { it.memberId == memberId }
                ?: throw BusinessException(ErrorCode.PLAN_REVIEW_NOT_FOUND)
        if (review.result == Verdict.FAIL) throw BusinessException(ErrorCode.PLAN_REVIEW_FAILED)
        if (review.appId != null) throw BusinessException(ErrorCode.PLAN_REVIEW_USED)
        return planReviewId
    }

    /** 등록한 앱을 검토에 기록합니다. 같은 검토는 다시 쓸 수 없습니다. */
    fun link(
        planReviewId: Long?,
        appId: Long,
    ) {
        if (planReviewId != null) reviews.markUsed(planReviewId, appId)
    }
}
