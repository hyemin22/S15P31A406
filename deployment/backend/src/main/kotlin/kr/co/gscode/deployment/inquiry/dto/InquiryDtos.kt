package kr.co.gscode.deployment.inquiry.dto

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import kr.co.gscode.deployment.inquiry.domain.InquiryCategory
import kr.co.gscode.deployment.inquiry.domain.InquirySource
import kr.co.gscode.deployment.inquiry.domain.InquiryStatus
import kr.co.gscode.deployment.inquiry.domain.InquiryType
import kr.co.gscode.deployment.inquiry.repository.InquiryAttachmentRow
import kr.co.gscode.deployment.inquiry.repository.InquiryReplyRow
import kr.co.gscode.deployment.inquiry.repository.InquiryRow
import java.time.OffsetDateTime

private const val REQUIRED = "필수 값입니다."

/**
 * 문의 접수(INQ-01)와 고치기(INQ-07)입니다. 필수 값이 빠지면 `error.fields`로 알려 주려고 nullable로 받고 검증합니다.
 * 고치기는 보낸 값으로 모두 바꾸므로 선택 항목을 빼면 비웁니다.
 */
data class CreateInquiryRequest(
    @field:NotNull(message = REQUIRED)
    @field:Schema(
        description =
            "문의 유형. 보안: SECURITY_INCIDENT(보안 사고·접근 통제 이상, 작성자·관리자만 봄), SECURITY_POLICY / " +
                "배포 플랫폼: LOGIN_ACCESS, APP_SETUP, DEVELOP_CHECK, DEV_DEPLOY, PUBLISH_REVIEW, APP_RUNTIME, PLATFORM_POLICY / " +
                "데이터: DATA_CONNECTION, DATA_PROVISION, DATA_POLICY / 기타: OTHER, TRIAGE_NEEDED(원인·담당 영역 확인 필요)",
    )
    val inquiryType: InquiryType?,
    @field:NotBlank(message = REQUIRED)
    @field:Size(max = 100, message = "100자 이하로 입력해야 합니다.")
    @field:Schema(description = "문제와 필요한 도움을 한 줄로 요약한 제목")
    val title: String?,
    @field:NotBlank(message = REQUIRED)
    @field:Size(max = 4000, message = "4000자 이하로 입력해야 합니다.")
    @field:Schema(
        description =
            "하려던 작업 → 발생한 문제 → 시도한 조치·결과 → 관리자 도움이 필요한 이유 → 요청 사항 순서로 씁니다. " +
                "다른 사용자도 볼 수 있으므로 비밀값·회사 데이터·로그 원문·대화 전체를 넣지 않습니다.",
    )
    val content: String?,
    @field:Schema(description = "관련 앱(프로젝트) ID. 내가 만든 앱만 고를 수 있고, 앱 만들기 전·플랫폼 전체 문의면 비웁니다.")
    val projectId: Long? = null,
    @field:Size(max = 50, message = "50자 이하로 입력해야 합니다.")
    @field:Schema(description = "확인된 오류 코드(예: ERR-COMMON-07)")
    val errorCode: String? = null,
    @field:Size(max = 300, message = "300자 이하로 입력해야 합니다.")
    @field:Pattern(regexp = "[^\\r\\n]*", message = "한 줄로 입력해야 합니다.")
    @field:Schema(description = "민감정보를 뺀 오류 메시지 한 줄")
    val errorMessage: String? = null,
)

/** 답 달기(INQ-04)입니다. */
data class CreateInquiryReplyRequest(
    @field:NotBlank(message = REQUIRED)
    @field:Size(max = 4000, message = "4000자 이하로 입력해야 합니다.")
    @field:Schema(description = "답 내용. 비밀값·회사 데이터·로그 원문을 넣지 않습니다.")
    val content: String?,
)

/** 관리자 문의 처리(INQ-06)입니다. 하나 이상 보내야 합니다. 추가 정보 요청·답변 완료로 바꿀 때는 [reply]가 필요합니다. */
data class ProcessInquiryRequest(
    val status: InquiryStatus? = null,
    val inquiryType: InquiryType? = null,
    @field:Size(max = 4000, message = "4000자 이하로 입력해야 합니다.")
    val reply: String? = null,
)

data class InquiryProjectRef(
    val projectId: Long,
    val name: String,
)

/** 작성자입니다. 화면은 「이름(사번) / 부서」로 보이고, 사번 · 부서가 없으면 null입니다(S15P31A406-490). */
data class InquiryMemberRef(
    val memberId: Long,
    val name: String,
    val employeeNo: String?,
    val department: String?,
)

/** 문의 목록(INQ-02)의 한 줄입니다. `inquiryId`가 화면의 문의 번호입니다. */
data class InquirySummaryResponse(
    val inquiryId: Long,
    val category: InquiryCategory,
    val inquiryType: InquiryType,
    val title: String,
    val status: InquiryStatus,
    val source: InquirySource,
    val project: InquiryProjectRef?,
    val author: InquiryMemberRef,
    @field:Schema(description = "답 수(관리자의 분류·상태 변경 기록은 빼고 셈)")
    val replyCount: Long,
    val lastRepliedAt: OffsetDateTime?,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
) {
    companion object {
        fun of(row: InquiryRow) =
            InquirySummaryResponse(
                inquiryId = row.inquiryId,
                category = row.type.category,
                inquiryType = row.type,
                title = row.title,
                status = row.status,
                source = row.source,
                project = row.project(),
                author = row.author(),
                replyCount = row.replyCount,
                lastRepliedAt = row.lastRepliedAt,
                createdAt = row.createdAt,
                updatedAt = row.updatedAt,
            )
    }
}

/** 글 · 답의 첨부(INQ-08, S15P31A406-491)입니다. 내려받기는 INQ-09입니다. */
data class InquiryAttachmentResponse(
    val attachmentId: Long,
    val fileName: String,
    @field:Schema(description = "서버가 파일 앞부분으로 정한 형식(image/png, image/jpeg, image/gif, image/webp, application/pdf, text/plain)")
    val contentType: String,
    val sizeBytes: Long,
    val createdAt: OffsetDateTime,
) {
    companion object {
        fun of(row: InquiryAttachmentRow) =
            InquiryAttachmentResponse(row.attachmentId, row.fileName, row.contentType, row.sizeBytes, row.createdAt)
    }
}

data class InquiryReplyResponse(
    val replyId: Long,
    val author: InquiryReplyAuthor,
    val content: String,
    @field:Schema(description = "관리자가 문의 유형·상태를 바꾸거나 작성자가 글을 고친 기록이면 true")
    val system: Boolean,
    val createdAt: OffsetDateTime,
    @field:Schema(description = "이 답의 첨부(올린 순서). 변경 기록은 늘 비어 있음")
    val attachments: List<InquiryAttachmentResponse>,
) {
    companion object {
        fun of(
            row: InquiryReplyRow,
            attachments: List<InquiryAttachmentRow>,
        ) = InquiryReplyResponse(
            replyId = row.replyId,
            author = InquiryReplyAuthor(row.authorId, row.authorName, row.authorEmployeeNo, row.authorDepartment, row.authorAdmin),
            content = row.content,
            system = row.system,
            createdAt = row.createdAt,
            attachments = attachments.map(InquiryAttachmentResponse::of),
        )
    }
}

data class InquiryReplyAuthor(
    val memberId: Long,
    val name: String,
    val employeeNo: String?,
    val department: String?,
    @field:Schema(description = "쓴 사람이 지금 관리자인지")
    val admin: Boolean,
)

/** 문의 상세(INQ-01·03·04·06·07)입니다. `duplicated`는 접수(INQ-01)에만 있습니다. */
data class InquiryDetailResponse(
    val inquiryId: Long,
    val category: InquiryCategory,
    val inquiryType: InquiryType,
    val title: String,
    val status: InquiryStatus,
    val source: InquirySource,
    val project: InquiryProjectRef?,
    val author: InquiryMemberRef,
    val replyCount: Long,
    val lastRepliedAt: OffsetDateTime?,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
    val content: String,
    val errorCode: String?,
    val errorMessage: String?,
    val closedAt: OffsetDateTime?,
    @field:Schema(description = "작성자가 마지막으로 글을 고친 일시. 고친 적이 없으면 null")
    val editedAt: OffsetDateTime?,
    @field:Schema(description = "배포 포털의 문의 상세 주소")
    val portalUrl: String,
    @field:Schema(description = "글의 첨부(올린 순서). 답의 첨부는 replies[].attachments")
    val attachments: List<InquiryAttachmentResponse>,
    val replies: List<InquiryReplyResponse>,
    @field:JsonInclude(JsonInclude.Include.NON_NULL)
    @field:Schema(description = "접수(INQ-01)에서 이미 접수된 같은 문의를 돌려주면 true")
    val duplicated: Boolean? = null,
) {
    companion object {
        fun of(
            row: InquiryRow,
            replies: List<InquiryReplyRow>,
            attachments: List<InquiryAttachmentRow>,
            portalUrl: String,
            duplicated: Boolean? = null,
        ) = InquiryDetailResponse(
            inquiryId = row.inquiryId,
            category = row.type.category,
            inquiryType = row.type,
            title = row.title,
            status = row.status,
            source = row.source,
            project = row.project(),
            author = row.author(),
            replyCount = row.replyCount,
            lastRepliedAt = row.lastRepliedAt,
            createdAt = row.createdAt,
            updatedAt = row.updatedAt,
            content = row.content,
            errorCode = row.errorCode,
            errorMessage = row.errorMessage,
            closedAt = row.closedAt,
            editedAt = row.editedAt,
            portalUrl = portalUrl,
            attachments = attachments.filter { it.replyId == null }.map(InquiryAttachmentResponse::of),
            replies = replies.map { reply -> InquiryReplyResponse.of(reply, attachments.filter { it.replyId == reply.replyId }) },
            duplicated = duplicated,
        )
    }
}

private fun InquiryRow.author() = InquiryMemberRef(authorId, authorName, authorEmployeeNo, authorDepartment)

private fun InquiryRow.project(): InquiryProjectRef? {
    val id = appId ?: return null
    return InquiryProjectRef(id, appName.orEmpty())
}
