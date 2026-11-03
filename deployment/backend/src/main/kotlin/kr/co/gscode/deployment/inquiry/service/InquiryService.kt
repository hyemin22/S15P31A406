package kr.co.gscode.deployment.inquiry.service

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.response.PageResponse
import kr.co.gscode.deployment.inquiry.domain.InquiryCategory
import kr.co.gscode.deployment.inquiry.domain.InquirySource
import kr.co.gscode.deployment.inquiry.domain.InquiryStatus
import kr.co.gscode.deployment.inquiry.domain.InquiryType
import kr.co.gscode.deployment.inquiry.dto.CreateInquiryRequest
import kr.co.gscode.deployment.inquiry.dto.InquiryDetailResponse
import kr.co.gscode.deployment.inquiry.dto.InquirySummaryResponse
import kr.co.gscode.deployment.inquiry.dto.ProcessInquiryRequest
import kr.co.gscode.deployment.inquiry.repository.InquiryFilter
import kr.co.gscode.deployment.inquiry.repository.InquiryLockRow
import kr.co.gscode.deployment.inquiry.repository.InquiryRepository
import kr.co.gscode.deployment.inquiry.repository.InquiryRow
import kr.co.gscode.deployment.inquiry.repository.NewInquiry
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.repository.AppRepository
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 배포 포털 문의 게시판(INQ-01~06, S15P31A406-434). AI로 해결하기 어려운 오류 · 정책 질문을 관리자에게 전달합니다.
 *
 * - 로그인한 사용자는 모두 문의를 보고, 보안 사고 문의([InquiryType.restricted])는 작성자와 관리자만 봅니다. 볼 수 없으면 없는 문의처럼 ERR-INQ-01입니다.
 * - 답은 작성자와 관리자, 닫기는 작성자, 처리(상태 · 문의 유형)는 관리자만 합니다. 종료된 문의는 바꿀 수 없습니다(ERR-INQ-02).
 * - 같은 작성자의 종료 전 같은 문의(문의 유형 · 관련 앱 · 제목)는 새로 만들지 않고 그 문의를 돌려줍니다.
 */
@Service
@Transactional(readOnly = true)
class InquiryService(
    private val inquiryRepository: InquiryRepository,
    private val memberRepository: MemberRepository,
    private val appRepository: AppRepository,
    private val notifier: InquiryNotifier,
    @Value("\${gscode.mcp.portal-url:https://localhost:5173}") private val portalUrl: String,
) {
    /** INQ-01 문의 접수. 새로 만들었으면 `duplicated`가 false, 같은 문의가 있어 그 문의를 돌려주면 true입니다. */
    @Transactional
    fun create(
        memberId: Long,
        request: CreateInquiryRequest,
        source: InquirySource,
    ): InquiryDetailResponse {
        val member = activeMember(memberId)
        val appId = request.projectId?.also { checkOwnApp(member, it) }
        val inquiry =
            NewInquiry(
                authorId = member.id,
                appId = appId,
                type = checkNotNull(request.inquiryType),
                title = checkNotNull(request.title).trim(),
                content = checkNotNull(request.content).trim(),
                errorCode = request.errorCode?.trim()?.ifEmpty { null },
                errorMessage = request.errorMessage?.trim()?.ifEmpty { null },
                source = source,
            )
        val createdId = inquiryRepository.insertIfAbsent(inquiry)
        if (createdId == null) {
            val existingId = checkNotNull(inquiryRepository.findOpenDuplicate(inquiry)) { "중복으로 막힌 문의를 찾지 못했습니다." }
            return detailOf(requireRow(existingId), duplicated = true)
        }
        val created = requireRow(createdId)
        notifier.received(created)
        return detailOf(created, duplicated = false)
    }

    /** INQ-02 문의 목록. 최근 변경순이고, [mine]이면 내가 올린 문의만 봅니다. [keyword]는 제목 · 작성자 이름에서 찾습니다. */
    fun list(
        memberId: Long,
        mine: Boolean,
        status: InquiryStatus?,
        category: InquiryCategory?,
        type: InquiryType?,
        keyword: String?,
        page: Int,
        size: Int,
    ): PageResponse<InquirySummaryResponse> {
        val member = activeMember(memberId)
        val types =
            when {
                type != null -> listOf(type).filter { category == null || it.category == category }
                category != null -> InquiryType.entries.filter { it.category == category }
                else -> null
            }
        // 카테고리와 맞지 않는 문의 유형을 함께 고르면 맞는 문의가 없습니다.
        if (types?.isEmpty() == true) return PageResponse(emptyList(), page, 0)
        val filter =
            InquiryFilter(
                memberId = member.id,
                admin = member.isAdmin,
                mine = mine,
                status = status,
                types = types,
                pattern = likePattern(keyword),
            )
        return PageResponse(
            data = inquiryRepository.findAll(filter, size, (page - 1).toLong() * size).map(InquirySummaryResponse::of),
            page = page,
            totalCount = inquiryRepository.count(filter),
        )
    }

    /** INQ-03 문의 상세 */
    fun detail(
        memberId: Long,
        inquiryId: Long,
    ): InquiryDetailResponse {
        val member = activeMember(memberId)
        val row =
            inquiryRepository.find(inquiryId)?.takeIf { canView(member, it.authorId, it.type) }
                ?: throw BusinessException(ErrorCode.INQUIRY_NOT_FOUND)
        return detailOf(row)
    }

    /**
     * INQ-04 답 달기. 관리자가 답하면 접수 문의는 처리 중이 되고 작성자에게 알립니다.
     * 작성자가 답하면 추가 정보 요청 · 답변 완료 문의는 처리 중으로 돌아가고 관리자에게 알립니다.
     */
    @Transactional
    fun reply(
        memberId: Long,
        inquiryId: Long,
        content: String,
    ): InquiryDetailResponse {
        val member = activeMember(memberId)
        val locked = lockVisible(member, inquiryId)
        if (!member.isAdmin && locked.authorId != member.id) throw BusinessException(ErrorCode.FORBIDDEN)
        if (locked.status == InquiryStatus.CLOSED) throw BusinessException(ErrorCode.INQUIRY_CLOSED)
        val text = content.trim()
        inquiryRepository.insertReply(inquiryId, member.id, text, system = false)
        val next =
            when {
                member.isAdmin && locked.status == InquiryStatus.RECEIVED -> InquiryStatus.IN_PROGRESS
                !member.isAdmin && locked.status in REOPENED_BY_AUTHOR -> InquiryStatus.IN_PROGRESS
                else -> locked.status
            }
        inquiryRepository.update(inquiryId, next, locked.type)
        val row = requireRow(inquiryId)
        if (member.isAdmin) {
            notifier.processed(row, member.id, text, changedStatus = next.takeIf { it != locked.status })
        } else {
            notifier.authorReplied(row, text)
        }
        return detailOf(row)
    }

    /** INQ-05 문의 닫기. 작성자만 닫고, 알리지 않습니다. */
    @Transactional
    fun close(
        memberId: Long,
        inquiryId: Long,
    ): InquiryDetailResponse {
        val member = activeMember(memberId)
        val locked = lockVisible(member, inquiryId)
        if (locked.authorId != member.id) throw BusinessException(ErrorCode.FORBIDDEN)
        if (locked.status == InquiryStatus.CLOSED) throw BusinessException(ErrorCode.INQUIRY_CLOSED)
        inquiryRepository.update(inquiryId, InquiryStatus.CLOSED, locked.type)
        return detailOf(requireRow(inquiryId))
    }

    /**
     * INQ-06 관리자 문의 처리. 답 → 문의 유형 변경 기록 → 상태 변경 기록 순서로 남깁니다.
     * 추가 정보 요청 · 답변 완료로 바꿀 때는 같은 요청에 답이 있어야 하고(ERR-INQ-03), 접수로 되돌릴 수는 없습니다.
     * 상태 없이 답만 달면 접수 문의는 처리 중이 됩니다. 답이나 상태가 바뀌면 작성자에게 알립니다.
     */
    @Transactional
    fun process(
        memberId: Long,
        inquiryId: Long,
        request: ProcessInquiryRequest,
    ): InquiryDetailResponse {
        val member = activeMember(memberId)
        if (!member.isAdmin) throw BusinessException(ErrorCode.FORBIDDEN)
        val reply = request.reply?.trim()?.ifEmpty { null }
        if (request.status == null && request.inquiryType == null && reply == null) throw BusinessException(ErrorCode.INVALID_REQUEST)
        if (request.status == InquiryStatus.RECEIVED) throw BusinessException(ErrorCode.INVALID_REQUEST)
        if (request.status in REPLY_REQUIRED && reply == null) throw BusinessException(ErrorCode.INQUIRY_REPLY_REQUIRED)
        val locked = inquiryRepository.lock(inquiryId) ?: throw BusinessException(ErrorCode.INQUIRY_NOT_FOUND)
        if (locked.status == InquiryStatus.CLOSED) throw BusinessException(ErrorCode.INQUIRY_CLOSED)

        reply?.let { inquiryRepository.insertReply(inquiryId, member.id, it, system = false) }
        val type = request.inquiryType ?: locked.type
        if (type != locked.type) {
            inquiryRepository.insertReply(
                inquiryId,
                member.id,
                "문의 유형을 ${locked.type.label}에서 ${type.label}(으)로 바꿨습니다.",
                system = true,
            )
        }
        val status =
            request.status
                ?: if (reply != null && locked.status == InquiryStatus.RECEIVED) InquiryStatus.IN_PROGRESS else locked.status
        if (status != locked.status) {
            inquiryRepository.insertReply(inquiryId, member.id, "상태를 ${status.label}(으)로 바꿨습니다.", system = true)
        }
        inquiryRepository.update(inquiryId, status, type)
        val row = requireRow(inquiryId)
        val changedStatus = status.takeIf { it != locked.status }
        if (reply != null || changedStatus != null) notifier.processed(row, member.id, reply, changedStatus)
        return detailOf(row)
    }

    private fun activeMember(memberId: Long): Member =
        memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive } ?: throw BusinessException(ErrorCode.UNAUTHORIZED)

    /** 관련 앱은 내가 만든(담당한) 앱만 고릅니다(관리자는 모든 앱). 없거나 폐기된 앱은 ERR-PROJ-01입니다. */
    private fun checkOwnApp(
        member: Member,
        projectId: Long,
    ) {
        val app =
            appRepository.findByIdOrNull(projectId)?.takeUnless { it.isDisposed } ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        if (app.owner.id != member.id && !member.isAdmin) throw BusinessException(ErrorCode.INQUIRY_APP_NOT_OWNED)
    }

    private fun canView(
        member: Member,
        authorId: Long,
        type: InquiryType,
    ): Boolean = !type.restricted || member.isAdmin || authorId == member.id

    private fun lockVisible(
        member: Member,
        inquiryId: Long,
    ): InquiryLockRow =
        inquiryRepository.lock(inquiryId)?.takeIf { canView(member, it.authorId, it.type) }
            ?: throw BusinessException(ErrorCode.INQUIRY_NOT_FOUND)

    private fun requireRow(inquiryId: Long) = inquiryRepository.find(inquiryId) ?: throw BusinessException(ErrorCode.INQUIRY_NOT_FOUND)

    private fun detailOf(
        row: InquiryRow,
        duplicated: Boolean? = null,
    ) = InquiryDetailResponse.of(
        row,
        inquiryRepository.findReplies(row.inquiryId),
        "${portalUrl.trimEnd('/')}/inquiries/${row.inquiryId}",
        duplicated,
    )

    /** PROJ-01과 같은 검색 규칙입니다. `%`·`_`도 글자 그대로 찾도록 `!`로 이스케이프합니다. 비었으면 조건을 걸지 않습니다. */
    private fun likePattern(keyword: String?): String? {
        val trimmed = keyword?.trim()?.lowercase().orEmpty()
        if (trimmed.isEmpty()) return null
        return "%" + trimmed.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"
    }

    private val Member.isAdmin: Boolean
        get() = role == MemberRole.ADMIN

    private companion object {
        /** 작성자가 답하면 처리 중으로 돌아가는 상태입니다. */
        val REOPENED_BY_AUTHOR = setOf(InquiryStatus.NEED_INFO, InquiryStatus.ANSWERED)

        /** 바꿀 때 같은 요청에 답이 있어야 하는 상태입니다. */
        val REPLY_REQUIRED = setOf(InquiryStatus.NEED_INFO, InquiryStatus.ANSWERED)
    }
}
