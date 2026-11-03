package kr.co.gscode.deployment.inquiry.domain

/** 문의 카테고리입니다. 저장하지 않고 [InquiryType]에서 정합니다. */
enum class InquiryCategory(
    val label: String,
) {
    SECURITY("보안"),
    PLATFORM("배포 플랫폼"),
    DATA("데이터"),
    OTHER("기타 · 분류 어려움"),
}

/** 문의 유형(`inquiry_type`)입니다. 카테고리는 유형마다 하나로 정해져 맞지 않는 조합이 생기지 않습니다. */
enum class InquiryType(
    val category: InquiryCategory,
    val label: String,
) {
    SECURITY_INCIDENT(InquiryCategory.SECURITY, "보안 사고 · 접근 통제 이상"),
    SECURITY_POLICY(InquiryCategory.SECURITY, "보안 검사 · 정책 질문"),
    LOGIN_ACCESS(InquiryCategory.PLATFORM, "로그인 · 접근"),
    APP_SETUP(InquiryCategory.PLATFORM, "앱 생성 · 개발 준비"),
    DEVELOP_CHECK(InquiryCategory.PLATFORM, "개발 · 검사"),
    DEV_DEPLOY(InquiryCategory.PLATFORM, "확인용 배포"),
    PUBLISH_REVIEW(InquiryCategory.PLATFORM, "공개 요청 · 심사"),
    APP_RUNTIME(InquiryCategory.PLATFORM, "앱 실행 · 운영"),
    PLATFORM_POLICY(InquiryCategory.PLATFORM, "플랫폼 정책 질문"),
    DATA_CONNECTION(InquiryCategory.DATA, "데이터 연결 오류"),
    DATA_PROVISION(InquiryCategory.DATA, "데이터 제공 · 구조 문제"),
    DATA_POLICY(InquiryCategory.DATA, "데이터 정책 질문"),
    OTHER(InquiryCategory.OTHER, "기타"),
    TRIAGE_NEEDED(InquiryCategory.OTHER, "원인 · 담당 영역 확인 필요"),
    ;

    /** 취약점이 드러날 수 있어 작성자와 관리자만 보는 유형입니다. */
    val restricted: Boolean
        get() = this == SECURITY_INCIDENT

    companion object {
        /** 작성자 · 관리자가 아니면 목록에서 빼는 유형입니다. */
        val RESTRICTED: List<InquiryType> = entries.filter { it.restricted }
    }
}

/** 문의 상태(`inquiry_status`)입니다. 종료(`CLOSED`)되면 다시 열 수 없습니다. */
enum class InquiryStatus(
    val label: String,
) {
    RECEIVED("접수"),
    IN_PROGRESS("처리 중"),
    NEED_INFO("추가 정보 요청"),
    ANSWERED("답변 완료"),
    CLOSED("종료"),
}

/** 접수 경로(`inquiry_source`)입니다. MCP 도구로 부르면 [MCP], 포털에서 부르면 [PORTAL]입니다. */
enum class InquirySource { MCP, PORTAL }
