package kr.co.gscode.auth.appaccess.service

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

enum class AppAccessEnvironment { DEV, PROD }

data class AuthorizedAppAccess(
    val appId: Long,
    val environment: AppAccessEnvironment,
    val memberId: Long,
)

data class AppAccessRecord(
    val access: AuthorizedAppAccess,
    val accessedAt: Instant,
) {
    // 큐에서 기다리는 사이 자정이 지나도 허용한 요청 시점의 KST 날짜를 유지합니다.
    val accessDate: LocalDate = accessedAt.atZone(ZoneId.of("Asia/Seoul")).toLocalDate()
}
