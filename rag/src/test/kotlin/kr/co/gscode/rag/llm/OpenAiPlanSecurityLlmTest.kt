package kr.co.gscode.rag.llm

import kr.co.gscode.rag.review.Concern
import kr.co.gscode.rag.review.FeatureEvidence
import kr.co.gscode.rag.review.PlanFeature
import kr.co.gscode.rag.review.SecurityTopic
import kr.co.gscode.rag.review.Verdict
import kr.co.gscode.rag.store.PolicyChunk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class OpenAiPlanSecurityLlmTest {
    private var system = ""
    private var user = ""

    @Test
    fun `추출은 기획서와 프로젝트 종류를 넘기고 코드 블록에 싸인 JSON도 읽는다`() {
        val llm =
            llm(
                """
                결과입니다.
                ```json
                {"features":[
                  {"featureId":"F1","featureName":"차트 보기","concerns":[]},
                  {"featureName":"명단 내려받기","concerns":[
                    {"topic":"DOWNLOAD_EXPORT","statement":"고객 명단을 엑셀로 내려받는다"},
                    {"topic":"개인정보 처리","statement":"이름과 연락처를 보여 준다"},
                    {"topic":"UNKNOWN","statement":"모르는 주제"},
                    {"topic":"LOGGING","statement":"  "}
                  ]}
                ]}
                ```
                """.trimIndent(),
            )

        val features = llm.extract("# 고객 관리", "fullstack")

        assertTrue(user.contains("프로젝트 종류: fullstack"))
        assertTrue(user.contains("# 고객 관리"))
        assertTrue(system.contains("DOWNLOAD_EXPORT"))
        assertEquals(listOf("F1", "F2"), features.map { it.featureId })
        assertEquals(
            listOf(
                Concern(SecurityTopic.DOWNLOAD_EXPORT, "고객 명단을 엑셀로 내려받는다"),
                Concern(SecurityTopic.PERSONAL_DATA, "이름과 연락처를 보여 준다"),
            ),
            features[1].concerns,
        )
    }

    @Test
    fun `판정은 기능별 사실과 정책 조각을 넘기고, 의견이 있으면 FAIL, 없으면 PASS로 읽는다`() {
        val llm =
            llm(
                """
                {"judgments":[
                  {"featureId":"F2","opinion":{"finding":"명단 전체를 내려받습니다.","suggestion":"필요한 열만 내려받게 합니다.","citedChunkIds":[7,"8","x"]}},
                  {"featureId":"F3","opinion":null},
                  {"featureId":"F4","opinion":{"finding":"  ","citedChunkIds":[7]}},
                  {"featureId":"F5","opinion":"문자열 의견"},
                  {"opinion":{"finding":"기능 ID가 없습니다."}}
                ]}
                """.trimIndent(),
            )
        val evidence =
            listOf(
                FeatureEvidence(
                    PlanFeature("F2", "명단 내려받기", listOf(Concern(SecurityTopic.DOWNLOAD_EXPORT, "고객 명단을 엑셀로 내려받는다"))),
                    listOf(PolicyChunk(7, "personal-data", "개인정보 보호법", "출처", "내려받기", "필요한 최소한만 처리한다", true, 0.9)),
                ),
            )

        val judgments = llm.judge(evidence)

        assertTrue(user.contains("<feature id=\"F2\" name=\"명단 내려받기\">"))
        assertTrue(user.contains("[다운로드와 내보내기] 고객 명단을 엑셀로 내려받는다"))
        assertTrue(user.contains("<chunk id=\"7\" document=\"개인정보 보호법\" heading=\"내려받기\" platformHandled=\"true\">"))
        assertEquals(listOf("F2", "F3", "F4", "F5"), judgments.map { it.featureId })
        assertEquals(listOf(Verdict.FAIL, Verdict.PASS, Verdict.PASS, Verdict.PASS), judgments.map { it.verdict })
        assertEquals("필요한 열만 내려받게 합니다.", judgments[0].suggestion)
        assertEquals(listOf(7L, 8L), judgments[0].citedChunkIds)
        assertTrue(judgments.drop(1).all { it.suggestion == null && it.citedChunkIds.isEmpty() })
    }

    @Test
    fun `JSON이 아니거나 필요한 배열이 없으면 호출 실패로 던진다`() {
        assertFailsWith<LlmCallFailedException> { llm("JSON이 아닙니다").extract("PLAN", "frontend") }
        assertFailsWith<LlmCallFailedException> { llm("{\"features\": [}").extract("PLAN", "frontend") }
        assertFailsWith<LlmCallFailedException> { llm("{\"items\":[]}").extract("PLAN", "frontend") }
        assertFailsWith<LlmCallFailedException> { llm("{\"features\":[]}").judge(emptyList()) }
    }

    private fun llm(answer: String) =
        OpenAiPlanSecurityLlm(
            LlmChat { system, user ->
                this.system = system
                this.user = user
                answer
            },
        )
}
