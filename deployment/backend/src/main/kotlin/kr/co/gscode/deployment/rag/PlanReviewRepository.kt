package kr.co.gscode.deployment.rag

import kr.co.gscode.rag.review.Verdict
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.readValue
import java.sql.ResultSet
import java.time.OffsetDateTime

/**
 * 기획서 보안 검토 결과(`plan_review`)를 읽고 씁니다. 프로젝트 등록(PROJ-04)이 확인하는 값(요청자·결과·등록한 앱)만 컬럼으로 두고,
 * 응답에만 쓰는 값은 [PlanReviewDetail]로 묶어 jsonb 한 컬럼에 둡니다.
 */
@Repository
class PlanReviewRepository(
    private val jdbc: NamedParameterJdbcTemplate,
    private val json: JsonMapper,
) {
    fun insert(
        memberId: Long,
        result: Verdict,
        detail: PlanReviewDetail,
    ): PlanReviewRow {
        val id =
            jdbc.queryForObject(
                """
                INSERT INTO plan_review (member_id, result, detail)
                VALUES (:memberId, CAST(:result AS plan_review_result), CAST(:detail AS jsonb))
                RETURNING plan_review_id
                """.trimIndent(),
                MapSqlParameterSource()
                    .addValue("memberId", memberId)
                    .addValue("result", result.name)
                    .addValue("detail", json.writeValueAsString(detail)),
                Long::class.java,
            )
        return checkNotNull(find(checkNotNull(id)))
    }

    fun find(planReviewId: Long): PlanReviewRow? =
        jdbc.query("$SELECT WHERE plan_review_id = :id", mapOf("id" to planReviewId)) { rs, _ -> rs.toRow() }.firstOrNull()

    /** 프로젝트 등록(PROJ-04)이 검토를 쓰기 전에 행을 잠급니다. 같은 검토로 동시에 등록해도 하나만 성공합니다. */
    fun findForUpdate(planReviewId: Long): PlanReviewRow? =
        jdbc.query("$SELECT WHERE plan_review_id = :id FOR UPDATE", mapOf("id" to planReviewId)) { rs, _ -> rs.toRow() }.firstOrNull()

    fun markUsed(
        planReviewId: Long,
        appId: Long,
    ) {
        jdbc.update(
            "UPDATE plan_review SET app_id = :appId WHERE plan_review_id = :id AND app_id IS NULL",
            mapOf("id" to planReviewId, "appId" to appId),
        )
    }

    private fun ResultSet.toRow() =
        PlanReviewRow(
            planReviewId = getLong("plan_review_id"),
            memberId = getLong("member_id"),
            result = Verdict.valueOf(getString("result")),
            detail = json.readValue(getString("detail")),
            appId = getObject("app_id") as Long?,
            createdAt = getObject("created_at", OffsetDateTime::class.java),
        )

    private companion object {
        const val SELECT =
            "SELECT plan_review_id, member_id, result::text AS result, detail::text AS detail, app_id, created_at FROM plan_review"
    }
}

/** `plan_review.detail`입니다. [planHash]는 PLAN.md의 SHA-256이며 원문은 저장하지 않습니다. */
data class PlanReviewDetail(
    val projectType: String,
    val planHash: String,
    val items: List<PlanReviewItem>,
    val documentVersions: Map<String, String>,
    val llmAvailable: Boolean,
)

data class PlanReviewRow(
    val planReviewId: Long,
    val memberId: Long,
    val result: Verdict,
    val detail: PlanReviewDetail,
    val appId: Long?,
    val createdAt: OffsetDateTime,
) {
    fun toResponse() =
        PlanReviewResponse(
            reviewId = planReviewId,
            result = result,
            pass = result == Verdict.PASS,
            items = detail.items,
            documentVersions = detail.documentVersions,
            llmAvailable = detail.llmAvailable,
            createdAt = createdAt,
        )
}
