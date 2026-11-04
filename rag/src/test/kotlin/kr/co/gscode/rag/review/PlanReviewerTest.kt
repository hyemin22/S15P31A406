package kr.co.gscode.rag.review

import kr.co.gscode.rag.search.PolicyLookup
import kr.co.gscode.rag.store.PolicyChunk
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlanReviewerTest {
    private val chunk = PolicyChunk(1, "personal-data", "개인정보", "출처", "내려받기", "본문", false, 0.9)
    private val lookup =
        PolicyLookup { concerns ->
            if (concerns.any { it.topic == SecurityTopic.DOWNLOAD_EXPORT }) listOf(chunk) else emptyList()
        }

    private val features =
        listOf(
            PlanFeature("chart", "차트 보기", emptyList()),
            PlanFeature("export", "엑셀 내려받기", listOf(Concern(SecurityTopic.DOWNLOAD_EXPORT, "고객 명단을 엑셀로 내려받는다"))),
            PlanFeature("log", "요청 로그", listOf(Concern(SecurityTopic.LOGGING, "요청 본문을 로그로 남긴다"))),
        )

    @Test
    fun `관심사 없는 기능은 PASS, 조각 없는 기능은 확인 필요, 나머지는 판정을 검증해 기획서 순서로 돌려준다`() {
        var judged: List<FeatureEvidence> = emptyList()
        val llm =
            fakeLlm(features) { evidence ->
                judged = evidence
                listOf(Judgment("export", Verdict.FAIL, "명단 전체를 내려받습니다.", "필요한 열만 내려받게 합니다.", listOf(1)))
            }

        val outcome = PlanReviewer(llm, lookup).review("PLAN", "fullstack")

        assertEquals(listOf("export"), judged.map { it.feature.featureId })
        assertEquals(listOf("chart", "export", "log"), outcome.items.map { it.featureId })
        assertEquals(listOf(Verdict.PASS, Verdict.FAIL, Verdict.NEEDS_REVIEW), outcome.items.map { it.verdict })
        assertEquals(Verdict.FAIL, outcome.result)
        assertTrue(outcome.llmAvailable)
    }

    @Test
    fun `모든 기능에 관심사가 없으면 판정 LLM을 부르지 않고 PASS다`() {
        val llm = fakeLlm(listOf(features[0])) { error("부르지 않아야 합니다.") }

        val outcome = PlanReviewer(llm, lookup).review("PLAN", "frontend")

        assertEquals(Verdict.PASS, outcome.result)
    }

    @Test
    fun `LLM이 연결되지 않으면 기획서 전체를 확인 필요로 돌려준다`() {
        val outcome = PlanReviewer(UnavailablePlanSecurityLlm(), lookup).review("PLAN", "frontend")

        assertEquals(Verdict.NEEDS_REVIEW, outcome.result)
        assertEquals(listOf(PlanReviewer.WHOLE_PLAN_ID), outcome.items.map { it.featureId })
        assertFalse(outcome.llmAvailable)
    }

    @Test
    fun `LLM이 실패하거나 시간을 넘기면 LLM을 쓰지 못한 것으로 본다`() {
        val failing = fakeLlm(features) { throw IllegalStateException("모델 오류") }
        val slow =
            fakeLlm(features) {
                Thread.sleep(2_000)
                emptyList()
            }

        assertFalse(PlanReviewer(failing, lookup).review("PLAN", "frontend").llmAvailable)
        val timedOut = PlanReviewer(slow, lookup, timeout = Duration.ofMillis(200)).review("PLAN", "frontend")
        assertFalse(timedOut.llmAvailable)
        assertTrue(
            timedOut.items
                .single()
                .finding
                .contains("초 안에"),
        )
    }

    @Test
    fun `기능을 찾지 못하면 확인 필요다`() {
        val outcome = PlanReviewer(fakeLlm(emptyList()) { emptyList() }, lookup).review("PLAN", "frontend")

        assertEquals(Verdict.NEEDS_REVIEW, outcome.result)
        assertTrue(outcome.llmAvailable)
    }

    private fun fakeLlm(
        features: List<PlanFeature>,
        judge: (List<FeatureEvidence>) -> List<Judgment>,
    ) = object : PlanSecurityLlm {
        override fun extract(
            planMarkdown: String,
            projectType: String,
        ) = features

        override fun judge(evidence: List<FeatureEvidence>) = judge(evidence)
    }
}
