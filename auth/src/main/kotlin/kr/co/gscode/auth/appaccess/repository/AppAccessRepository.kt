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
 * @property stopping 운영 관리가 앱을 중지하는 중(`STOP_STARTED` 뒤 결과 없음). 중지 절차가 실행을 멈추기 전에 사용자 요청과 쓰기를 막도록
 *   `STOPPED`와 같이 닫습니다(운영 관리 기능 명세 9.3.6, 미결 18).
 * @property starting 운영 관리가 앱을 재시작하는 중(`RESTART_STARTED` 뒤 결과 없음). 헬스체크·지표 서비스 토큰만
 *   상태가 바뀌기 전에 통과시켜 작업이 기동을 확인하게 합니다(운영 관리 기능 명세 9.3.10).
 * @property inOperation 운영 관리 정리 작업(중지·재시작·삭제·복구 등)이 진행 중. 중지된 앱의 확인용 주소는 작업이 없을 때만 엽니다(S15P31A406-399).
 * @property accessScope 운영 주소의 공개 범위. 가장 최근에 승인된 공개 요청에서 고른 대상이고, 승인된 요청이 없으면 사내 전체입니다(S15P31A406-418).
 */
data class AppAccess(
    val appId: Long,
    val ownerId: Long,
    val status: String,
    val developmentImage: String?,
    val publicImage: String?,
    val stopping: Boolean = false,
    val starting: Boolean = false,
    val inOperation: Boolean = false,
    val accessScope: AppAccessScope = AppAccessScope(),
)

/** 운영 주소를 열 대상입니다. 사내 전체이거나, 회원의 부서가 [departments]에 있거나, 회원 ID가 [memberIds]에 있으면 엽니다. */
data class AppAccessScope(
    val companyWide: Boolean = true,
    val departments: List<String> = emptyList(),
    val memberIds: List<Long> = emptyList(),
)

@Repository
class AppAccessRepository(
    private val jdbc: JdbcTemplate,
) {
    fun find(domain: String): AppAccess? =
        jdbc
            .query(
                // 진행 중인 정리 작업은 운영 관리의 공유 DB 함수로 판단합니다(작업 기록 lifecycle_event 기준).
                // 공개 범위는 가장 최근에 승인된 공개 요청의 값이고, 없으면 사내 전체입니다(이 기능 전에 공개된 앱 호환).
                """
                SELECT a.app_id, a.owner_id, a.status::text AS status, a.develop_image_name, a.deploy_image_name,
                    ops_app_current_operation(a.app_id) AS operation,
                    COALESCE(scope.access_company_wide, true) AS access_company_wide,
                    ARRAY(SELECT d.department FROM publish_request_access_department d
                          WHERE d.publish_request_id = scope.publish_request_id ORDER BY d.department) AS access_departments,
                    ARRAY(SELECT m.member_id FROM publish_request_access_member m
                          WHERE m.publish_request_id = scope.publish_request_id ORDER BY m.member_id) AS access_member_ids
                FROM app a
                LEFT JOIN LATERAL (
                    SELECT r.publish_request_id, r.access_company_wide FROM publish_request r
                    WHERE r.app_id = a.app_id AND r.status = 'APPROVED'
                    ORDER BY r.closed_at DESC NULLS LAST, r.publish_request_id DESC
                    LIMIT 1
                ) scope ON true
                WHERE a.domain = ? AND a.status <> 'DISPOSED'
                """.trimIndent(),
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
                        rs.getString("operation") == "RESTART",
                        rs.getString("operation") != null,
                        AppAccessScope(
                            rs.getBoolean("access_company_wide"),
                            (rs.getArray("access_departments").array as Array<*>).map { it as String },
                            (rs.getArray("access_member_ids").array as Array<*>).map { (it as Number).toLong() },
                        ),
                    )
                },
                domain,
            ).singleOrNull()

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
