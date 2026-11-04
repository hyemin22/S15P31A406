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
 * 기획서(PLAN.md)를 기능별로 보안 검토합니다(ADR 0044 결정 3).
 *
 * ```text
 * ① 추출(LLM)    PLAN.md → 기능별 관심사
 *                 관심사 없는 기능 → PASS
 * ② 검색(플랫폼) 관심사마다 질의 하나 → 정책 조각
 *                 조각 없는 기능 → PASS(근거 없이 막지 않음)
 * ③ 판정(LLM)    남은 기능의 사실과 조각 → 판정·근거·수정 제안
 * ④ 검증(플랫폼) VerdictValidator
 * ```
 *
 * LLM이 없거나 실패·시간 초과(①부터 ③까지 [timeout])면 판정하지 못한 것이므로 결과 대신 [PlanReviewUnavailableException]을 던집니다.
 */
class PlanReviewer(
    private val llm: PlanSecurityLlm,
    private val policies: PolicyLookup,
    private val validator: VerdictValidator = VerdictValidator(),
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
            val noConcern = features.filter { it.concerns.isEmpty() }.map(::passWithoutConcern)
            val searched = features.filter { it.concerns.isNotEmpty() }.map { FeatureEvidence(it, policies.find(it.concerns)) }
            val noEvidence = searched.filter { it.chunks.isEmpty() }.map { noPolicy(it.feature) }
            val toJudge = searched.filter { it.chunks.isNotEmpty() }
            val judged = if (toJudge.isEmpty()) emptyList() else validator.apply(toJudge, withDeadline(deadline) { llm.judge(toJudge) })
            val byId = (noConcern + noEvidence + judged).associateBy { it.featureId }
            return PlanReviewOutcome.of(features.mapNotNull { byId[it.featureId] })
        } catch (e: PlanSecurityLlmUnavailableException) {
            throw PlanReviewUnavailableException("판정 LLM이 연결되지 않아 보안 검사를 하지 못했습니다.", e)
        } catch (e: TimeoutException) {
            log.warn("기획서 보안 검토 시간 초과({})", timeout)
            throw PlanReviewUnavailableException("보안 검사가 ${timeout.seconds}초 안에 끝나지 않았습니다.", e)
        } catch (e: LlmCallException) {
            log.warn("기획서 보안 검토 LLM 호출 실패", e.cause)
            throw PlanReviewUnavailableException("판정 LLM 호출이 실패해 보안 검사를 하지 못했습니다.", e.cause)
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

    private fun passWithoutConcern(feature: PlanFeature) =
        FeatureResult(feature.featureId, feature.featureName, Verdict.PASS, "보안 검토가 필요한 내용이 없습니다.", null, emptyList())

    private fun noPolicy(feature: PlanFeature) =
        FeatureResult(
            feature.featureId,
            feature.featureName,
            Verdict.PASS,
            "관련 정책 문서를 찾지 못했습니다.",
            null,
            emptyList(),
        )

    private class LlmCallException(
        cause: Throwable,
    ) : RuntimeException(cause)

    private companion object {
        private val log = LoggerFactory.getLogger(PlanReviewer::class.java)
    }
}
