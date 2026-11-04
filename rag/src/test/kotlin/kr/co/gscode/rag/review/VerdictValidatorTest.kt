package kr.co.gscode.rag.review

import kr.co.gscode.rag.store.PolicyChunk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VerdictValidatorTest {
    private val validator = VerdictValidator()
    private val feature = PlanFeature("f1", "엑셀 내려받기", listOf(Concern(SecurityTopic.DOWNLOAD_EXPORT, "고객 명단을 엑셀로 내려받는다")))
    private val policy = chunk(10, platformHandled = false)
    private val loginPolicy = chunk(11, platformHandled = true)
    private val evidence = listOf(FeatureEvidence(feature, listOf(policy, loginPolicy)))

    @Test
    fun `근거를 든 FAIL은 그대로 두고 인용을 문서 정보로 바꾼다`() {
        val result = validator.apply(evidence, listOf(judgment(Verdict.FAIL, 10))).single()

        assertEquals(Verdict.FAIL, result.verdict)
        assertEquals("수정 제안", result.suggestion)
        assertEquals(listOf(Citation(10, "personal-data", "개인정보", "섹션10", "출처")), result.citations)
    }

    @Test
    fun `넘기지 않은 조각을 인용하면 버리고 근거가 없는 FAIL은 확인 필요로 낮춘다`() {
        val result = validator.apply(evidence, listOf(judgment(Verdict.FAIL, 999))).single()

        assertEquals(Verdict.NEEDS_REVIEW, result.verdict)
        assertTrue(result.citations.isEmpty())
        assertTrue(result.finding.contains("정책 근거를 확인하지 못해"))
    }

    @Test
    fun `플랫폼이 처리하는 조각만 든 FAIL은 확인 필요로 낮춘다`() {
        val result = validator.apply(evidence, listOf(judgment(Verdict.FAIL, 11))).single()

        assertEquals(Verdict.NEEDS_REVIEW, result.verdict)
        assertEquals(listOf(11L), result.citations.map { it.chunkId })
    }

    @Test
    fun `플랫폼 처리 조각과 일반 조각을 함께 들면 FAIL을 유지한다`() {
        assertEquals(Verdict.FAIL, validator.apply(evidence, listOf(judgment(Verdict.FAIL, 11, 10))).single().verdict)
    }

    @Test
    fun `판정에서 빠진 기능은 확인 필요이고 모르는 기능의 판정은 버린다`() {
        val results = validator.apply(evidence, listOf(judgment(Verdict.PASS).copy(featureId = "unknown")))

        assertEquals(listOf("f1"), results.map { it.featureId })
        assertEquals(Verdict.NEEDS_REVIEW, results.single().verdict)
    }

    @Test
    fun `PASS와 NEEDS_REVIEW는 근거가 없어도 그대로 둔다`() {
        assertEquals(Verdict.PASS, validator.apply(evidence, listOf(judgment(Verdict.PASS))).single().verdict)
        assertEquals(Verdict.NEEDS_REVIEW, validator.apply(evidence, listOf(judgment(Verdict.NEEDS_REVIEW))).single().verdict)
    }

    private fun judgment(
        verdict: Verdict,
        vararg cited: Long,
    ) = Judgment("f1", verdict, "설명", "수정 제안", cited.toList())

    private fun chunk(
        id: Long,
        platformHandled: Boolean,
    ) = PolicyChunk(id, "personal-data", "개인정보", "출처", "섹션$id", "본문", platformHandled, 0.9)
}
