package kr.co.gscode.deployment.inquiry.repository

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Types
import java.time.OffsetDateTime

/** 문의 첨부(`inquiry_attachment`)를 읽고 씁니다(INQ-08~10, S15P31A406-491). 빼면 `removed_at`만 남기고 행은 지우지 않습니다. */
@Repository
class InquiryAttachmentRepository(
    private val jdbc: NamedParameterJdbcTemplate,
) {
    fun insert(attachment: NewInquiryAttachment): InquiryAttachmentRow =
        jdbc
            .query(
                """
                INSERT INTO inquiry_attachment (inquiry_id, inquiry_reply_id, uploader_id, file_name, content_type, size_bytes, storage_key)
                VALUES (:inquiryId, :replyId, :uploaderId, :fileName, :contentType, :sizeBytes, :storageKey)
                RETURNING *
                """.trimIndent(),
                MapSqlParameterSource()
                    .addValue("inquiryId", attachment.inquiryId)
                    .addValue("replyId", attachment.replyId, Types.BIGINT)
                    .addValue("uploaderId", attachment.uploaderId)
                    .addValue("fileName", attachment.fileName)
                    .addValue("contentType", attachment.contentType)
                    .addValue("sizeBytes", attachment.sizeBytes)
                    .addValue("storageKey", attachment.storageKey),
            ) { rs, _ -> rs.toRow() }
            .first()

    fun find(attachmentId: Long): InquiryAttachmentRow? =
        jdbc
            .query(
                "SELECT * FROM inquiry_attachment WHERE inquiry_attachment_id = :attachmentId",
                mapOf("attachmentId" to attachmentId),
            ) { rs, _ -> rs.toRow() }
            .firstOrNull()

    /** 문의의 빼지 않은 첨부를 올린 순서대로 봅니다(글 · 답 모두). */
    fun findByInquiry(inquiryId: Long): List<InquiryAttachmentRow> =
        jdbc.query(
            """
            SELECT * FROM inquiry_attachment
            WHERE inquiry_id = :inquiryId AND removed_at IS NULL
            ORDER BY created_at, inquiry_attachment_id
            """.trimIndent(),
            mapOf("inquiryId" to inquiryId),
        ) { rs, _ -> rs.toRow() }

    /** 글([replyId]가 null) 또는 답 하나에 붙은 빼지 않은 첨부의 크기 합계(바이트)입니다. */
    fun totalSize(
        inquiryId: Long,
        replyId: Long?,
    ): Long =
        jdbc.queryForObject(
            """
            SELECT COALESCE(sum(size_bytes), 0) FROM inquiry_attachment
            WHERE inquiry_id = :inquiryId AND inquiry_reply_id IS NOT DISTINCT FROM :replyId AND removed_at IS NULL
            """.trimIndent(),
            MapSqlParameterSource().addValue("inquiryId", inquiryId).addValue("replyId", replyId, Types.BIGINT),
            Long::class.java,
        ) ?: 0

    /** 이 문의의 답(변경 기록 제외)을 쓴 회원 ID입니다. 없거나 변경 기록이면 null입니다. */
    fun findReplyAuthor(
        inquiryId: Long,
        replyId: Long,
    ): Long? =
        jdbc
            .queryForList(
                "SELECT author_id FROM inquiry_reply WHERE inquiry_reply_id = :replyId AND inquiry_id = :inquiryId AND NOT system",
                mapOf("replyId" to replyId, "inquiryId" to inquiryId),
                Long::class.java,
            ).firstOrNull()

    fun markRemoved(attachmentId: Long) {
        jdbc.update(
            "UPDATE inquiry_attachment SET removed_at = clock_timestamp() WHERE inquiry_attachment_id = :attachmentId",
            mapOf("attachmentId" to attachmentId),
        )
    }

    private fun ResultSet.toRow() =
        InquiryAttachmentRow(
            attachmentId = getLong("inquiry_attachment_id"),
            inquiryId = getLong("inquiry_id"),
            replyId = getObject("inquiry_reply_id", java.lang.Long::class.java)?.toLong(),
            uploaderId = getLong("uploader_id"),
            fileName = getString("file_name"),
            contentType = getString("content_type"),
            sizeBytes = getLong("size_bytes"),
            storageKey = getString("storage_key"),
            createdAt = getObject("created_at", OffsetDateTime::class.java),
            removedAt = getObject("removed_at", OffsetDateTime::class.java),
        )
}

/** 새 첨부입니다. [replyId]가 null이면 글에 붙습니다. */
data class NewInquiryAttachment(
    val inquiryId: Long,
    val replyId: Long?,
    val uploaderId: Long,
    val fileName: String,
    val contentType: String,
    val sizeBytes: Long,
    val storageKey: String,
)

data class InquiryAttachmentRow(
    val attachmentId: Long,
    val inquiryId: Long,
    val replyId: Long?,
    val uploaderId: Long,
    val fileName: String,
    val contentType: String,
    val sizeBytes: Long,
    val storageKey: String,
    val createdAt: OffsetDateTime,
    val removedAt: OffsetDateTime?,
)
