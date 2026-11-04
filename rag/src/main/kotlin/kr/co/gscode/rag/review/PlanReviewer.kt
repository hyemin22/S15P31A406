package kr.co.gscode.rag.review

import kr.co.gscode.rag.search.PolicyLookup
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 기획서(PLAN.md)를 기능별로 보안 검토해 근거 있는 의견을 만듭니다(ADR 0044 결정 3, ADR 0048).
 *
 * ```text
 * ① 추출(LLM)    PLAN.md → 기능별 관심사
 *                 관심사 없는 기능 → 의견 없음
 * ② 검색(플랫폼) 관심사마다 질의 하나 → 정책 조각
 *                 조각 없는 기능 → 의견 없음(근거 없는 의견을 남기지 않음)
 * ③ 판정(LLM)    남은 기능의 사실과 조각 → 의견(설명·수정 제안·근거) 또는 없음
 * ④ 검증(플랫폼) OpinionValidator
 * ```
 *
 * LLM이 없거나 실패·시간 초과(①부터 ③까지 [timeout])면 검토하지 못한 것이므로 결과 대신 [PlanReviewUnavailableException]을 던집니다.
 */
class PlanReviewer(
    private val llm: PlanSecurityLlm,
    private val policies: PolicyLookup,
    private val validator: OpinionValidator = OpinionValidator(),
    private val timeout: Duration = Duration.ofSeconds(60),
    private val executor: ExecutorService = Executors.newVirtualThreadPerTaskExecutor(),
) {
    fun review(
        planMarkdown: String,
        projectType: String,
    ): PlanReviewOutcome {
        val deadline = System.nanoTime() + timeout.toNanos()
        try {
            val features = withDeadline(deadline) { llm.extract(planMarkdown, projectType) }.distinctBy { it.featureId }
            val searched = features.filter { it.concerns.isNotEmpty() }.map { FeatureEvidence(it, policies.find(it.concerns)) }
            val toJudge = searched.filter { it.chunks.isNotEmpty() }
            val judged = if (toJudge.isEmpty()) emptyList() else validator.apply(toJudge, withDeadline(deadline) { llm.judge(toJudge) })
            val byId = judged.associateBy { it.featureId }
            return PlanReviewOutcome(features.map { byId[it.featureId] ?: FeatureResult(it.featureId, it.featureName, null) })
        } catch (e: PlanSecurityLlmUnavailableException) {
            throw PlanReviewUnavailableException("판정 LLM이 연결되지 않아 보안 검토를 하지 못했습니다.", e)
        } catch (e: TimeoutException) {
            log.warn("기획서 보안 검토 시간 초과({})", timeout)
            throw PlanReviewUnavailableException("보안 검토가 ${timeout.seconds}초 안에 끝나지 않았습니다.", e)
        } catch (e: LlmCallException) {
            log.warn("기획서 보안 검토 LLM 호출 실패", e.cause)
            throw PlanReviewUnavailableException("판정 LLM 호출이 실패해 보안 검토를 하지 못했습니다.", e.cause)
        }
    }

    /** 남은 시간 안에 LLM을 부릅니다. 시간을 넘기면 호출을 끊고 [TimeoutException]을 던집니다. */
    private fun <T> withDeadline(
        deadline: Long,
        call: () -> T,
    ): T {
        val remaining = deadline - System.nanoTime()
        if (remaining <= 0) throw TimeoutException()
        val future = CompletableFuture.supplyAsync(call, executor)
        return try {
            future.get(remaining, TimeUnit.NANOSECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            throw e
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is PlanSecurityLlmUnavailableException) throw cause
            throw LlmCallException(cause ?: e)
        }
    }

    private class LlmCallException(
        cause: Throwable,
    ) : RuntimeException(cause)

    private companion object {
        private val log = LoggerFactory.getLogger(PlanReviewer::class.java)
    }
}
