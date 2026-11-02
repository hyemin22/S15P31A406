package kr.co.gscode.deployment.accessscope

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse
import kr.co.gscode.deployment.member.domain.MemberStatus
import kr.co.gscode.deployment.member.repository.MemberRepository
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 공개 범위 선택용 부서 목록과 사용자 확인입니다. 활동 중인(ACTIVE) 회원만 봅니다. 공개 요청(DEP-02)도 같은 기준으로 고른 값을 확인합니다.
 * 직원 정보를 모으지 못하도록 부서는 이름만 주고, 사용자는 이름과 사번이 모두 맞을 때만 한 명을 줍니다(S15P31A406-428).
 */
@Service
@Transactional(readOnly = true)
class AccessScopeService(
    private val memberRepository: MemberRepository,
    private val memberLookupLimiter: MemberLookupLimiter,
) {
    /** SCOPE-01. 부서가 비었거나 공백뿐인 회원은 뺍니다. */
    fun departments(): List<DepartmentResponse> = memberRepository.findDepartmentNames(MemberStatus.ACTIVE).map { DepartmentResponse(it) }

    /**
     * SCOPE-02. 이름과 사번은 앞뒤 공백을 지우고 비교합니다. 이름은 정확히, 사번은 영문 대소문자만 무시하고 정확히 맞아야 합니다.
     * 이름만 맞든 둘 다 틀리든 같은 「찾지 못함」입니다. 비었거나 너무 길면 400 `error.fields`(`name`·`employeeNo`)이고,
     * 같은 회원이 1분에 [MemberLookupLimiter.LOOKUPS_PER_MINUTE]번을 넘게 부르면 ERR-SCOPE-01(429)입니다.
     */
    fun findMember(
        requesterId: Long,
        name: String,
        employeeNo: String,
    ): MemberLookupResponse {
        val trimmedName = name.trim()
        val trimmedEmployeeNo = employeeNo.trim()
        val errors =
            listOfNotNull(
                invalid("name", trimmedName, "이름을 입력하세요.", MAX_NAME_LENGTH),
                invalid("employeeNo", trimmedEmployeeNo, "사번을 입력하세요.", MAX_EMPLOYEE_NO_LENGTH),
            )
        if (errors.isNotEmpty()) throw BusinessException(ErrorCode.INVALID_REQUEST, errors)
        if (!memberLookupLimiter.tryAcquire(requesterId)) throw BusinessException(ErrorCode.MEMBER_LOOKUP_TOO_MANY)
        val member =
            memberRepository
                .findByNameAndEmployeeNo(trimmedName, trimmedEmployeeNo, PageRequest.of(0, 1), MemberStatus.ACTIVE)
                .firstOrNull() ?: return MemberLookupResponse.NOT_FOUND
        return MemberLookupResponse(true, ScopeMemberResponse(member.id, member.name, member.department))
    }

    private fun invalid(
        field: String,
        value: String,
        blankReason: String,
        maxLength: Int,
    ): ErrorResponse.FieldError? =
        when {
            value.isEmpty() -> ErrorResponse.FieldError(field, blankReason)
            value.length > maxLength -> ErrorResponse.FieldError(field, "${maxLength}자 이하여야 합니다.")
            else -> null
        }

    private companion object {
        const val MAX_NAME_LENGTH = 100
        const val MAX_EMPLOYEE_NO_LENGTH = 50
    }
}
