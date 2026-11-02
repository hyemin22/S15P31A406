package kr.co.gscode.deployment.accessscope

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse
import kr.co.gscode.deployment.member.domain.MemberStatus
import kr.co.gscode.deployment.member.repository.MemberRepository
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 공개 범위 선택용 부서 목록과 사용자 검색입니다. 활동 중인(ACTIVE) 회원만 봅니다. 공개 요청(DEP-02)도 같은 기준으로 고른 값을 확인합니다. */
@Service
@Transactional(readOnly = true)
class AccessScopeService(
    private val memberRepository: MemberRepository,
) {
    /** SCOPE-01. 부서가 비었거나 공백뿐인 회원은 세지 않습니다. */
    fun departments(): List<DepartmentResponse> =
        memberRepository.countByDepartment(MemberStatus.ACTIVE).map { DepartmentResponse(it.department, it.memberCount) }

    /** SCOPE-02. `%`·`_`도 글자 그대로 찾도록 `!`로 이스케이프합니다. 검색어가 비었거나 너무 길면 400 `error.fields`(`keyword`)입니다. */
    fun searchMembers(keyword: String): List<MemberCandidateResponse> {
        val trimmed = keyword.trim().lowercase()
        if (trimmed.isEmpty()) throw invalidKeyword("검색어를 입력하세요.")
        if (trimmed.length > MAX_KEYWORD_LENGTH) throw invalidKeyword("${MAX_KEYWORD_LENGTH}자 이하여야 합니다.")
        val pattern = "%" + trimmed.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"
        return memberRepository
            .search(pattern, PageRequest.of(0, MAX_MEMBERS), MemberStatus.ACTIVE)
            .map { MemberCandidateResponse(it.id, it.name, it.department, it.email) }
    }

    private fun invalidKeyword(reason: String) =
        BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError("keyword", reason)))

    private companion object {
        const val MAX_MEMBERS = 20
        const val MAX_KEYWORD_LENGTH = 100
    }
}
