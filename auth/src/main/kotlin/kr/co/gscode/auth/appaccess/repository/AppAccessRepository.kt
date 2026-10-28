package kr.co.gscode.auth.appaccess.repository

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

/** 앱 주소의 플랫폼 머리말(ADR 0024)에 보여 줄 이름입니다. */
data class AppShellNames(
    val appName: String,
    val memberName: String,
)

/**
 * 앱 주소를 열지 판단할 앱 정보입니다.
 *
 * @property stopping 운영 관리가 앱을 중지하는 중(`STOP_STARTED` 뒤 결과 없음). 중지 절차가 백업하기 전에 사용자 요청과 쓰기를 막도록
 *   `STOPPED`와 같이 닫습니다(운영 관리 기능 명세 9.3.6, 미결 18).
 * @property starting 운영 관리가 앱을 재시작·복구하는 중(`RESTART_STARTED`·`RESTORE_STARTED` 뒤 결과 없음). 헬스체크·지표 서비스 토큰만
 *   상태가 바뀌기 전에 통과시켜 작업이 기동을 확인하게 합니다(운영 관리 기능 명세 9.3.10).
 */
data class AppAccess(
    val appId: Long,
    val ownerId: Long,
    val status: String,
    val developmentImage: String?,
    val publicImage: String?,
    val stopping: Boolean = false,
    val starting: Boolean = false,
)

@Repository
class AppAccessRepository(
    private val jdbc: JdbcTemplate,
) {
    fun find(domain: String): AppAccess? =
        jdbc
            .query(
                // 진행 중인 정리 작업은 운영 관리의 공유 DB 함수로 판단합니다(작업 기록 lifecycle_event 기준).
                "SELECT app_id, owner_id, status::text, develop_image_name, deploy_image_name, " +
                    "ops_app_current_operation(app_id) AS operation " +
                    "FROM app WHERE domain = ? AND status <> 'DISPOSED'",
                {
                    rs,
                    _,
                    ->
                    AppAccess(
                        rs.getLong("app_id"),
                        rs.getLong("owner_id"),
                        rs.getString("status"),
                        rs.getString("develop_image_name"),
                        rs.getString("deploy_image_name"),
                        rs.getString("operation") == "STOP",
                        rs.getString("operation") in STARTING_OPERATIONS,
                    )
                },
                domain,
            ).singleOrNull()

    private companion object {
        /** 기동을 확인하는 정리 작업입니다. 복구(`RESTORE`)는 운영 관리 정리 2단계(ADR 0033)가 채택되면 생기지 않습니다. */
        val STARTING_OPERATIONS = setOf("RESTART", "RESTORE")
    }

    /** 머리말을 열 때(문서 이동마다 한 번)만 읽으므로 앱·회원 캐시 형식에 넣지 않습니다. */
    fun shellNames(
        domain: String,
        memberId: Long,
    ): AppShellNames? =
        jdbc
            .query(
                "SELECT a.name AS app_name, m.name AS member_name FROM app a JOIN member m ON m.member_id = ? " +
                    "WHERE a.domain = ? AND a.status <> 'DISPOSED'",
                { rs, _ -> AppShellNames(rs.getString("app_name"), rs.getString("member_name")) },
                memberId,
                domain,
            ).singleOrNull()
}
