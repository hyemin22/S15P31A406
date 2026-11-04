package kr.co.gscode.deployment.inquiry.service

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.inquiry.domain.InquiryAttachmentType
import kr.co.gscode.deployment.inquiry.domain.InquiryStatus
import kr.co.gscode.deployment.inquiry.domain.InquiryType
import kr.co.gscode.deployment.inquiry.dto.InquiryAttachmentResponse
import kr.co.gscode.deployment.inquiry.repository.InquiryAttachmentRepository
import kr.co.gscode.deployment.inquiry.repository.InquiryAttachmentRow
import kr.co.gscode.deployment.inquiry.repository.InquiryLockRow
import kr.co.gscode.deployment.inquiry.repository.InquiryRepository
import kr.co.gscode.deployment.inquiry.repository.NewInquiryAttachment
import kr.co.gscode.deployment.inquiry.storage.InquiryAttachmentStore
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.multipart.MultipartFile
import java.io.InputStream
import java.util.UUID

/**
 * 문의 첨부(INQ-08~10, S15P31A406-491). 글과 답에 스크린샷 · 파일을 붙이고, 문의를 볼 수 있는 사람이 내려받습니다.
 *
 * - 올리기 · 빼기는 그 글 · 답의 작성자만, 문의가 종료되기 전까지 합니다. 변경 기록(`system`)에는 붙이지 않습니다.
 * - 글 하나, 답 하나마다 빼지 않은 첨부 합계가 [MAX_TOTAL_BYTES]를 넘지 않습니다. 문의 행을 잠가 동시에 올려도 넘지 않게 셉니다.
 * - 형식은 [InquiryAttachmentType]으로 정하고, 파일은 [InquiryAttachmentStore]에 흘려보냅니다. 빼도 파일은 지우지 않습니다.
 */
@Service
@Transactional(readOnly = true)
class InquiryAttachmentService(
    private val inquiryRepository: InquiryRepository,
    private val attachmentRepository: InquiryAttachmentRepository,
    private val memberRepository: MemberRepository,
    private val store: InquiryAttachmentStore,
) {
    /** INQ-08 첨부 올리기. [replyId]가 null이면 글, 있으면 그 답에 붙입니다. */
    @Transactional
    fun upload(
        memberId: Long,
        inquiryId: Long,
        replyId: Long?,
        file: MultipartFile,
    ): InquiryAttachmentResponse {
        val member = activeMember(memberId)
        val locked = lockVisible(member, inquiryId)
        if (locked.status == InquiryStatus.CLOSED) throw BusinessException(ErrorCode.INQUIRY_CLOSED)
        val ownerId =
            if (replyId == null) {
                locked.authorId
            } else {
                attachmentRepository.findReplyAuthor(inquiryId, replyId) ?: throw BusinessException(ErrorCode.INQUIRY_ATTACHMENT_NOT_FOUND)
            }
        if (ownerId != member.id) throw BusinessException(ErrorCode.FORBIDDEN)
        if (file.isEmpty) throw BusinessException(ErrorCode.INVALID_REQUEST)
        if (attachmentRepository.totalSize(inquiryId, replyId) + file.size > MAX_TOTAL_BYTES) {
            throw BusinessException(ErrorCode.INQUIRY_ATTACHMENT_TOO_LARGE)
        }
        val fileName = cleanFileName(file.originalFilename)
        val head = file.inputStream.use { it.readNBytes(InquiryAttachmentType.HEAD_BYTES) }
        val type = InquiryAttachmentType.detect(fileName, head) ?: throw BusinessException(ErrorCode.INQUIRY_ATTACHMENT_INVALID_TYPE)

        val key = "inquiries/$inquiryId/${UUID.randomUUID()}"
        file.inputStream.use { store.put(key, it, file.size, type.contentType) }
        val row =
            attachmentRepository.insert(
                NewInquiryAttachment(
                    inquiryId = inquiryId,
                    replyId = replyId,
                    uploaderId = member.id,
                    fileName = fileName,
                    contentType = type.contentType,
                    sizeBytes = file.size,
                    storageKey = key,
                ),
            )
        return InquiryAttachmentResponse.of(row)
    }

    /** INQ-09 첨부 내려받기. 문의를 볼 수 있으면 받습니다. 스트림은 받은 쪽이 닫습니다. */
    fun download(
        memberId: Long,
        inquiryId: Long,
        attachmentId: Long,
    ): InquiryAttachmentFile {
        val member = activeMember(memberId)
        inquiryRepository.find(inquiryId)?.takeIf { canView(member, it.authorId, it.type) }
            ?: throw BusinessException(ErrorCode.INQUIRY_NOT_FOUND)
        val attachment = findAttached(inquiryId, attachmentId)
        val content = store.open(attachment.storageKey) ?: throw BusinessException(ErrorCode.INQUIRY_ATTACHMENT_NOT_FOUND)
        return InquiryAttachmentFile(attachment, content)
    }

    /** INQ-10 첨부 빼기. 올린 사람만 종료 전까지 뺍니다. 파일은 지우지 않습니다. */
    @Transactional
    fun remove(
        memberId: Long,
        inquiryId: Long,
        attachmentId: Long,
    ) {
        val member = activeMember(memberId)
        val locked = lockVisible(member, inquiryId)
        if (locked.status == InquiryStatus.CLOSED) throw BusinessException(ErrorCode.INQUIRY_CLOSED)
        val attachment = findAttached(inquiryId, attachmentId)
        if (attachment.uploaderId != member.id) throw BusinessException(ErrorCode.FORBIDDEN)
        attachmentRepository.markRemoved(attachmentId)
    }

    private fun findAttached(
        inquiryId: Long,
        attachmentId: Long,
    ): InquiryAttachmentRow =
        attachmentRepository.find(attachmentId)?.takeIf { it.inquiryId == inquiryId && it.removedAt == null }
            ?: throw BusinessException(ErrorCode.INQUIRY_ATTACHMENT_NOT_FOUND)

    private fun activeMember(memberId: Long): Member =
        memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive } ?: throw BusinessException(ErrorCode.UNAUTHORIZED)

    private fun canView(
        member: Member,
        authorId: Long,
        type: InquiryType,
    ): Boolean = !type.restricted || member.role == MemberRole.ADMIN || authorId == member.id

    private fun lockVisible(
        member: Member,
        inquiryId: Long,
    ): InquiryLockRow =
        inquiryRepository.lock(inquiryId)?.takeIf { canView(member, it.authorId, it.type) }
            ?: throw BusinessException(ErrorCode.INQUIRY_NOT_FOUND)

    companion object {
        /** 글 하나, 답 하나에 붙일 수 있는 첨부 합계(100MB)입니다. 업로드 한도(spring.servlet.multipart)와 같습니다. */
        const val MAX_TOTAL_BYTES = 100L * 1024 * 1024

        private const val MAX_FILE_NAME = 255

        /** 브라우저가 보낸 이름에서 경로와 제어 문자를 빼고 255자로 줄입니다. 확장자는 남깁니다. */
        fun cleanFileName(original: String?): String {
            val name =
                original
                    .orEmpty()
                    .substringAfterLast('/')
                    .substringAfterLast('\\')
                    .replace(Regex("\\p{Cntrl}"), "")
                    .trim()
            if (name.length <= MAX_FILE_NAME) return name
            val extension = name.substringAfterLast('.', "").take(20)
            val suffix = if (extension.isEmpty()) "" else ".$extension"
            return name.take(MAX_FILE_NAME - suffix.length) + suffix
        }
    }
}

/** 내려받을 첨부와 파일 스트림입니다. */
class InquiryAttachmentFile(
    val attachment: InquiryAttachmentRow,
    val content: InputStream,
)
