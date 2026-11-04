package kr.co.gscode.deployment.rag

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import tools.jackson.databind.json.JsonMapper
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** 검토 ID가 없을 때의 PROJ-04 확인입니다. 이 경우 DB를 읽지 않으므로 저장소는 연결 없이 만듭니다. */
class PlanReviewGateTest {
    private val repository = PlanReviewRepository(NamedParameterJdbcTemplate(unusedDataSource()), JsonMapper())

    @Test
    fun `검토를 필수로 켜면 검토 ID가 없는 등록을 거절한다`() {
        val gate = PlanReviewGate(RagProperties(enabled = true, planReviewRequired = true), repository)

        val error = assertFailsWith<BusinessException> { gate.claim(1, null) }

        assertEquals(ErrorCode.PLAN_REVIEW_REQUIRED, error.errorCode)
    }

    @Test
    fun `RAG가 꺼져 있으면 검토 ID를 보내도 확인하지 않는다`() {
        val gate = PlanReviewGate(RagProperties(enabled = false, planReviewRequired = true), repository)

        assertNull(gate.claim(1, null))
        assertNull(gate.claim(1, 99))
    }

    private fun unusedDataSource(): DataSource =
        java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(DataSource::class.java)) { _, _, _ ->
            error("DB를 읽지 않아야 합니다.")
        } as DataSource
}
