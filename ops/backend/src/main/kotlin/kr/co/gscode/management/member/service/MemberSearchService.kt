package kr.co.gscode.management.member.service

import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.ErrorResponse
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.domain.MemberStatus
import kr.co.gscode.management.member.dto.MemberSearchItem
import kr.co.gscode.management.member.repository.MemberRepository
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 회원을 이름·사번·부서·이메일로 검색합니다(OPS-13, 기능 명세서 9.1.8). 담당 현업자 변경 대화상자가 후보를 찾을 때 씁니다.
 * 회원 검색 USER-02는 인증 서버에 있어 운영 관리 화면에서 부르지 못하므로, 운영 관리 회원 테이블에서 직접 찾습니다.
 * 퇴사자는 담당자로 정할 수 없으므로 빼고, 이름순으로 최대 [MAX_RESULTS]명을 돌려줍니다.
 */
@Service
@Transactional(readOnly = true)
class MemberSearchService(
    private val currentMemberService: CurrentMemberService,
    private val memberRepository: MemberRepository,
) {
    /**
     * 활동 중인 회원을 이름·사번·부서·이메일의 일부로 찾는다.
     *
     * @param keyword 검색어. 앞뒤 공백은 무시하고 대소문자를 가리지 않는다
     * @return 이름순 최대 20명
     * @throws BusinessException 회원을 알 수 없을 때 (401, ERR-COMMON-02), 관리자가 아닐 때 (403, ERR-COMMON-03),
     *   검색어가 비었을 때 (400, ERR-COMMON-01)
     */
    fun search(keyword: String): List<MemberSearchItem> {
        currentMemberService.requireRole(MemberRole.ADMIN)
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) {
            throw BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError("keyword", "검색어를 입력하세요.")))
        }
        // 검색어의 `%`·`_`가 LIKE 와일드카드로 쓰이지 않게 이스케이프합니다.
        val escaped =
            trimmed
                .lowercase()
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_")
        return memberRepository
            .search("%$escaped%", MemberStatus.ACTIVE, PageRequest.of(0, MAX_RESULTS))
            .map(MemberSearchItem::from)
    }

    private companion object {
        const val MAX_RESULTS = 20
    }
}
