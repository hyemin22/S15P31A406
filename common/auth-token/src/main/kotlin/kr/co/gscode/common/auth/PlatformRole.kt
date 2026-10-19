package kr.co.gscode.common.auth

/** 플랫폼 역할입니다. JWT의 `roles` 클레임과 `member.role` 값이 이 이름을 씁니다. */
enum class PlatformRole {
    DEVELOPER,
    REVIEWER,
    ADMIN,
}
