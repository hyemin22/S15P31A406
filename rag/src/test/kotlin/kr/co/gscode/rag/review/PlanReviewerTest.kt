package kr.co.gscode.rag.review

import kr.co.gscode.rag.search.PolicyLookup
import kr.co.gscode.rag.store.PolicyChunk
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
    fun `관심사나 정책 조각이 없는 기능은 의견이 없고, 나머지는 의견을 검증해 기획서 순서로 돌려준다`() {
        var judged: List<FeatureEvidence> = emptyList()
        val llm =
            fakeLlm(features) { evidence ->
                judged = evidence
                listOf(Judgment("export", DraftOpinion("명단 전체를 내려받습니다.", "필요한 열만 내려받게 합니다.", listOf(1))))
            }

        val outcome = PlanReviewer(llm, lookup).review("PLAN", "fullstack")

        assertEquals(listOf("export"), judged.map { it.feature.featureId })
        assertEquals(listOf("chart", "export", "log"), outcome.items.map { it.featureId })
        assertEquals(listOf(null, "명단 전체를 내려받습니다.", null), outcome.items.map { it.opinion?.finding })
        assertEquals(
            listOf(1L),
            outcome.items[1]
                .opinion
                ?.citations
                ?.map { it.chunkId },
        )
    }

    @Test
    fun `모든 기능에 관심사가 없으면 판정 LLM을 부르지 않고 의견이 없다`() {
        val llm = fakeLlm(listOf(features[0])) { error("부르지 않아야 합니다.") }

        val outcome = PlanReviewer(llm, lookup).review("PLAN", "frontend")

        assertEquals(listOf("chart"), outcome.items.map { it.featureId })
        assertTrue(outcome.items.all { it.opinion == null })
    }

    @Test
    fun `LLM이 연결되지 않으면 판정하지 못했다는 예외를 던진다`() {
        val e =
            assertFailsWith<PlanReviewUnavailableException> {
                PlanReviewer(UnavailablePlanSecurityLlm(), lookup).review("PLAN", "frontend")
            }

        assertTrue(e.reason.contains("연결되지 않아"))
    }

    @Test
    fun `LLM이 실패하거나 시간을 넘기면 판정하지 못했다는 예외를 던진다`() {
        val failing = fakeLlm(features) { throw IllegalStateException("모델 오류") }
        val slow =
            fakeLlm(features) {
                Thread.sleep(2_000)
                emptyList()
            }

        assertFailsWith<PlanReviewUnavailableException> { PlanReviewer(failing, lookup).review("PLAN", "frontend") }
        val timedOut =
            assertFailsWith<PlanReviewUnavailableException> {
                PlanReviewer(slow, lookup, timeout = Duration.ofMillis(200)).review("PLAN", "frontend")
            }
        assertTrue(timedOut.reason.contains("초 안에"))
    }

    @Test
    fun `기능을 찾지 못하면 빈 결과다`() {
        val outcome = PlanReviewer(fakeLlm(emptyList()) { emptyList() }, lookup).review("PLAN", "frontend")

        assertTrue(outcome.items.isEmpty())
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
