package kr.co.gscode.deployment.releasetag

import java.sql.Connection
import java.time.OffsetDateTime

/** 공개 승인된(APPROVED) 요청과 그 산출물입니다. */
data class ApprovedRelease(
    val publishRequestId: Long,
    val projectId: Long,
    val imageName: String,
)

/**
 * 태그를 붙일 공개 승인 요청을 읽습니다. 배포 플랫폼의 재시도([ReleaseImageTagService])와 소급 적용([main])이 같은 쿼리를 씁니다.
 * 같은 산출물을 다시 승인한 요청(S15P31A406-423)도 따로 읽어, 요청마다 `release-{공개 요청 ID}`가 붙습니다.
 */
object ApprovedReleases {
    /** [since]가 있으면 그 뒤에 심사를 마친 요청만, 없으면 전부입니다. 요청 ID 순입니다. */
    fun read(
        connection: Connection,
        since: OffsetDateTime? = null,
    ): List<ApprovedRelease> {
        val sql =
            "SELECT publish_request_id, app_id, image_name FROM publish_request WHERE status = 'APPROVED'" +
                (if (since == null) "" else " AND closed_at >= ?") +
                " ORDER BY publish_request_id"
        return connection.prepareStatement(sql).use { statement ->
            since?.let { statement.setObject(1, it) }
            statement.executeQuery().use { rows ->
                buildList {
                    while (rows.next()) {
                        add(ApprovedRelease(rows.getLong(1), rows.getLong(2), rows.getString(3)))
                    }
                }
            }
        }
    }
}
