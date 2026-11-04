package kr.co.gscode.deployment.inquiry.repository

import kr.co.gscode.deployment.inquiry.domain.InquirySource
import kr.co.gscode.deployment.inquiry.domain.InquiryStatus
import kr.co.gscode.deployment.inquiry.domain.InquiryType
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Types
import java.time.OffsetDateTime

/** 작성자가 글을 고쳤을 때 남기는 변경 기록입니다(INQ-07). 상세의 `editedAt`은 이 기록의 마지막 시각입니다. */
const val INQUIRY_EDIT_RECORD = "작성자가 글을 고쳤습니다."

/**
 * 문의(`inquiry`)와 답 · 변경 기록(`inquiry_reply`)을 읽고 씁니다(INQ-01~07, S15P31A406-434 · 490).
 * 글은 지우지 않습니다. 작성자가 고치면 글 내용을 바꾸고, 이전 내용은 남기지 않습니다.
 */
@Repository
class InquiryRepository(
    private val jdbc: NamedParameterJdbcTemplate,
) {
    /**
     * 새 문의를 넣고 ID를 돌려줍니다. 같은 작성자에게 종료 전 같은 문의(문의 유형 · 관련 앱 · 제목)가 있으면
     * 넣지 않고 null입니다. 부분 고유 인덱스 `uk_inquiry_open_duplicate`로 막아 동시에 들어온 재시도도 한 건만 남습니다.
     */
    fun insertIfAbsent(inquiry: NewInquiry): Long? =
        jdbc
            .query(
                """
                INSERT INTO inquiry (author_id, app_id, inquiry_type, title, content, error_code, error_message, source)
                VALUES (:authorId, :appId, CAST(:type AS inquiry_type), :title, :content, :errorCode, :errorMessage,
                        CAST(:source AS inquiry_source))
                ON CONFLICT (author_id, inquiry_type, COALESCE(app_id, 0), title) WHERE status <> 'CLOSED' DO NOTHING
                RETURNING inquiry_id
                """.trimIndent(),
                MapSqlParameterSource()
                    .addValue("authorId", inquiry.authorId)
                    .addValue("appId", inquiry.appId, Types.BIGINT)
                    .addValue("type", inquiry.type.name)
                    .addValue("title", inquiry.title)
                    .addValue("content", inquiry.content)
                    .addValue("errorCode", inquiry.errorCode, Types.VARCHAR)
                    .addValue("errorMessage", inquiry.errorMessage, Types.VARCHAR)
                    .addValue("source", inquiry.source.name),
            ) { rs, _ -> rs.getLong(1) }
            .firstOrNull()

    /** 종료 전 같은 문의의 ID입니다. [insertIfAbsent]가 막은 문의를 찾거나, 고치기(INQ-07)에서 [exceptId] 문의를 빼고 겹치는지 봅니다. */
    fun findOpenDuplicate(
        inquiry: NewInquiry,
        exceptId: Long? = null,
    ): Long? =
        jdbc
            .queryForList(
                """
                SELECT inquiry_id FROM inquiry
                WHERE author_id = :authorId AND inquiry_type = CAST(:type AS inquiry_type)
                  AND COALESCE(app_id, 0) = COALESCE(:appId, 0) AND title = :title AND status <> 'CLOSED'
                  AND inquiry_id <> COALESCE(:exceptId, 0)
                """.trimIndent(),
                MapSqlParameterSource()
                    .addValue("authorId", inquiry.authorId)
                    .addValue("type", inquiry.type.name)
                    .addValue("appId", inquiry.appId, Types.BIGINT)
                    .addValue("title", inquiry.title)
                    .addValue("exceptId", exceptId, Types.BIGINT),
                Long::class.java,
            ).firstOrNull()

    /**
     * 작성자가 고친 글로 바꾸고 마지막 변경 일시를 지금으로 둡니다(INQ-07). 작성자 · 접수 경로 · 상태는 그대로입니다.
     * 다른 열린 문의와 같아지면 부분 고유 인덱스 `uk_inquiry_open_duplicate`가 막습니다.
     */
    fun edit(
        inquiryId: Long,
        inquiry: NewInquiry,
    ) {
        jdbc.update(
            """
            UPDATE inquiry
            SET app_id = :appId, inquiry_type = CAST(:type AS inquiry_type), title = :title, content = :content,
                error_code = :errorCode, error_message = :errorMessage, updated_at = clock_timestamp()
            WHERE inquiry_id = :inquiryId
            """.trimIndent(),
            MapSqlParameterSource()
                .addValue("inquiryId", inquiryId)
                .addValue("appId", inquiry.appId, Types.BIGINT)
                .addValue("type", inquiry.type.name)
                .addValue("title", inquiry.title)
                .addValue("content", inquiry.content)
                .addValue("errorCode", inquiry.errorCode, Types.VARCHAR)
                .addValue("errorMessage", inquiry.errorMessage, Types.VARCHAR),
        )
    }

    fun find(inquiryId: Long): InquiryRow? =
        jdbc
            .query("$SELECT_ROW WHERE i.inquiry_id = :inquiryId", mapOf("inquiryId" to inquiryId)) { rs, _ -> rs.toRow() }
            .firstOrNull()

    /** 문의 행을 잠그고 권한 · 상태 판단에 쓰는 값을 읽습니다. 답 · 닫기 · 처리를 한 번에 하나씩 합니다. */
    fun lock(inquiryId: Long): InquiryLockRow? =
        jdbc
            .query(
                "SELECT author_id, inquiry_type, status, source FROM inquiry WHERE inquiry_id = :inquiryId FOR UPDATE",
                mapOf("inquiryId" to inquiryId),
            ) { rs, _ ->
                InquiryLockRow(
                    authorId = rs.getLong("author_id"),
                    type = InquiryType.valueOf(rs.getString("inquiry_type")),
                    status = InquiryStatus.valueOf(rs.getString("status")),
                    source = InquirySource.valueOf(rs.getString("source")),
                )
            }.firstOrNull()

    /** 최근 변경순(같으면 문의 ID 역순) 목록입니다. */
    fun findAll(
        filter: InquiryFilter,
        limit: Int,
        offset: Long,
    ): List<InquiryRow> {
        val (where, params) = filter.toSql()
        return jdbc.query(
            "$SELECT_ROW WHERE $where ORDER BY i.updated_at DESC, i.inquiry_id DESC LIMIT :limit OFFSET :offset",
            params.addValue("limit", limit).addValue("offset", offset),
        ) { rs, _ -> rs.toRow() }
    }

    fun count(filter: InquiryFilter): Long {
        val (where, params) = filter.toSql()
        return jdbc.queryForObject(
            "SELECT count(*) FROM inquiry i JOIN member m ON m.member_id = i.author_id WHERE $where",
            params,
            Long::class.java,
        ) ?: 0
    }

    /** 답과 변경 기록을 쓴 순서대로 봅니다. 쓴 사람이 지금 관리자인지도 함께 읽습니다. */
    fun findReplies(inquiryId: Long): List<InquiryReplyRow> =
        jdbc.query(
            """
            SELECT r.inquiry_reply_id, r.author_id, m.name, m.employee_no, m.department, m.role, r.content, r.system, r.created_at
            FROM inquiry_reply r JOIN member m ON m.member_id = r.author_id
            WHERE r.inquiry_id = :inquiryId
            ORDER BY r.created_at, r.inquiry_reply_id
            """.trimIndent(),
            mapOf("inquiryId" to inquiryId),
        ) { rs, _ ->
            InquiryReplyRow(
                replyId = rs.getLong("inquiry_reply_id"),
                authorId = rs.getLong("author_id"),
                authorName = rs.getString("name"),
                authorEmployeeNo = rs.getString("employee_no"),
                authorDepartment = rs.getString("department"),
                authorAdmin = rs.getString("role") == "ADMIN",
                content = rs.getString("content"),
                system = rs.getBoolean("system"),
                createdAt = rs.getObject("created_at", OffsetDateTime::class.java),
            )
        }

    fun insertReply(
        inquiryId: Long,
        authorId: Long,
        content: String,
        system: Boolean,
    ) {
        jdbc.update(
            "INSERT INTO inquiry_reply (inquiry_id, author_id, content, system) VALUES (:inquiryId, :authorId, :content, :system)",
            mapOf("inquiryId" to inquiryId, "authorId" to authorId, "content" to content, "system" to system),
        )
    }

    /**
     * 상태 · 문의 유형을 바꾸고 마지막 변경 일시를 지금으로 둡니다. 종료면 종료 일시를 남깁니다.
     * 트랜잭션 시작 시각(`now()`)이 아니라 실제 시각(`clock_timestamp()`)을 써서, 같은 트랜잭션 안의 변경도 순서가 남습니다.
     */
    fun update(
        inquiryId: Long,
        status: InquiryStatus,
        type: InquiryType,
    ) {
        jdbc.update(
            """
            UPDATE inquiry
            SET status = CAST(:status AS inquiry_status), inquiry_type = CAST(:type AS inquiry_type), updated_at = clock_timestamp(),
                closed_at = CASE WHEN :status = 'CLOSED' THEN clock_timestamp() END
            WHERE inquiry_id = :inquiryId
            """.trimIndent(),
            mapOf("inquiryId" to inquiryId, "status" to status.name, "type" to type.name),
        )
    }

    private fun ResultSet.toRow() =
        InquiryRow(
            inquiryId = getLong("inquiry_id"),
            authorId = getLong("author_id"),
            authorName = getString("author_name"),
            authorEmployeeNo = getString("author_employee_no"),
            authorDepartment = getString("author_department"),
            appId = getObject("app_id", java.lang.Long::class.java)?.toLong(),
            appName = getString("app_name"),
            type = InquiryType.valueOf(getString("inquiry_type")),
            title = getString("title"),
            content = getString("content"),
            errorCode = getString("error_code"),
            errorMessage = getString("error_message"),
            status = InquiryStatus.valueOf(getString("status")),
            source = InquirySource.valueOf(getString("source")),
            replyCount = getLong("reply_count"),
            lastRepliedAt = getObject("last_replied_at", OffsetDateTime::class.java),
            createdAt = getObject("created_at", OffsetDateTime::class.java),
            updatedAt = getObject("updated_at", OffsetDateTime::class.java),
            closedAt = getObject("closed_at", OffsetDateTime::class.java),
            editedAt = getObject("edited_at", OffsetDateTime::class.java),
        )

    private companion object {
        /** 답 수와 마지막 답 일시는 변경 기록(`system`)을 빼고 셉니다. 마지막으로 고친 일시는 고치기 기록에서 읽습니다. */
        val SELECT_ROW =
            """
            SELECT i.*, m.name AS author_name, m.employee_no AS author_employee_no, m.department AS author_department, a.name AS app_name,
                   (SELECT count(*) FROM inquiry_reply r WHERE r.inquiry_id = i.inquiry_id AND NOT r.system) AS reply_count,
                   (SELECT max(r.created_at) FROM inquiry_reply r WHERE r.inquiry_id = i.inquiry_id AND NOT r.system) AS last_replied_at,
                   (SELECT max(r.created_at) FROM inquiry_reply r
                    WHERE r.inquiry_id = i.inquiry_id AND r.system AND r.content = '$INQUIRY_EDIT_RECORD') AS edited_at
            FROM inquiry i JOIN member m ON m.member_id = i.author_id LEFT JOIN app a ON a.app_id = i.app_id
            """.trimIndent()
    }
}

/** 새 문의입니다. [title]은 앞뒤 공백을 뺀 값입니다. */
data class NewInquiry(
    val authorId: Long,
    val appId: Long?,
    val type: InquiryType,
    val title: String,
    val content: String,
    val errorCode: String?,
    val errorMessage: String?,
    val source: InquirySource,
)

/**
 * 문의 목록(INQ-02)의 조건입니다. 관리자가 아니면 남이 쓴 보안 사고 문의([InquiryType.RESTRICTED])를 뺍니다.
 * [pattern]은 제목 · 작성자 이름을 소문자로 바꿔 LIKE로 비교하며 `!`로 `%`·`_`를 이스케이프합니다.
 */
data class InquiryFilter(
    val memberId: Long,
    val admin: Boolean,
    val mine: Boolean,
    val status: InquiryStatus?,
    val types: Collection<InquiryType>?,
    val pattern: String?,
) {
    fun toSql(): Pair<String, MapSqlParameterSource> {
        val conditions = mutableListOf<String>()
        val params = MapSqlParameterSource("memberId", memberId)
        if (!admin) {
            conditions += "(i.author_id = :memberId OR i.inquiry_type::text NOT IN (:restricted))"
            params.addValue("restricted", InquiryType.RESTRICTED.map { it.name })
        }
        if (mine) conditions += "i.author_id = :memberId"
        status?.let {
            conditions += "i.status = CAST(:status AS inquiry_status)"
            params.addValue("status", it.name)
        }
        types?.let {
            conditions += "i.inquiry_type::text IN (:types)"
            params.addValue("types", it.map(InquiryType::name))
        }
        pattern?.let {
            conditions += "(LOWER(i.title) LIKE :pattern ESCAPE '!' OR LOWER(m.name) LIKE :pattern ESCAPE '!')"
            params.addValue("pattern", it)
        }
        return (conditions.joinToString(" AND ").ifEmpty { "TRUE" }) to params
    }
}

data class InquiryRow(
    val inquiryId: Long,
    val authorId: Long,
    val authorName: String,
    val authorEmployeeNo: String?,
    val authorDepartment: String?,
    val appId: Long?,
    val appName: String?,
    val type: InquiryType,
    val title: String,
    val content: String,
    val errorCode: String?,
    val errorMessage: String?,
    val status: InquiryStatus,
    val source: InquirySource,
    val replyCount: Long,
    val lastRepliedAt: OffsetDateTime?,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
    val closedAt: OffsetDateTime?,
    val editedAt: OffsetDateTime?,
)

data class InquiryLockRow(
    val authorId: Long,
    val type: InquiryType,
    val status: InquiryStatus,
    val source: InquirySource,
)

data class InquiryReplyRow(
    val replyId: Long,
    val authorId: Long,
    val authorName: String,
    val authorEmployeeNo: String?,
    val authorDepartment: String?,
    val authorAdmin: Boolean,
    val content: String,
    val system: Boolean,
    val createdAt: OffsetDateTime,
)
