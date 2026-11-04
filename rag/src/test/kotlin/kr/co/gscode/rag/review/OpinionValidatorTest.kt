package kr.co.gscode.rag.review

import kr.co.gscode.rag.store.PolicyChunk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class OpinionValidatorTest {
    private val validator = OpinionValidator()
    private val feature = PlanFeature("f1", "엑셀 내려받기", listOf(Concern(SecurityTopic.DOWNLOAD_EXPORT, "고객 명단을 엑셀로 내려받는다")))
    private val policy = chunk(10, platformHandled = false)
    private val loginPolicy = chunk(11, platformHandled = true)
    private val evidence = listOf(FeatureEvidence(feature, listOf(policy, loginPolicy)))

    @Test
    fun `근거를 든 의견은 그대로 두고 인용을 문서 정보로 바꾼다`() {
        val opinion = assertNotNull(validator.apply(evidence, listOf(judgment(10))).single().opinion)

        assertEquals("설명", opinion.finding)
        assertEquals("수정 제안", opinion.suggestion)
        assertEquals(listOf(Citation(10, "personal-data", "개인정보", "섹션10", "출처")), opinion.citations)
    }

    @Test
    fun `넘기지 않은 조각만 인용한 의견은 버린다`() {
        assertNull(validator.apply(evidence, listOf(judgment(999))).single().opinion)
    }

    @Test
    fun `플랫폼이 처리하는 조각만 든 의견은 버린다`() {
        assertNull(validator.apply(evidence, listOf(judgment(11))).single().opinion)
    }

    @Test
    fun `플랫폼 처리 조각과 일반 조각을 함께 들면 의견을 남기고 넘기지 않은 조각은 인용에서 뺀다`() {
        val opinion = assertNotNull(validator.apply(evidence, listOf(judgment(11, 10, 999))).single().opinion)

        assertEquals(listOf(11L, 10L), opinion.citations.map { it.chunkId })
    }

    @Test
    fun `의견이 없거나 판정에서 빠진 기능은 의견 없음이고 모르는 기능의 판정은 버린다`() {
        assertNull(validator.apply(evidence, listOf(Judgment("f1", null))).single().opinion)

        val results = validator.apply(evidence, listOf(judgment(10).copy(featureId = "unknown")))
        assertEquals(listOf("f1"), results.map { it.featureId })
        assertNull(results.single().opinion)
    }

    private fun judgment(vararg cited: Long) = Judgment("f1", DraftOpinion("설명", "수정 제안", cited.toList()))

    private fun chunk(
        id: Long,
        platformHandled: Boolean,
    ) = PolicyChunk(id, "personal-data", "개인정보", "출처", "섹션$id", "본문", platformHandled, 0.9)
}
