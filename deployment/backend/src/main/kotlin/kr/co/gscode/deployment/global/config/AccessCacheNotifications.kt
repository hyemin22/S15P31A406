package kr.co.gscode.deployment.global.config

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component

/** NOTIFY는 현재 DB 트랜잭션이 커밋된 경우에만 인증 서버에 전달됩니다. */
@Component
class AccessCacheNotifications(
    private val jdbc: JdbcTemplate,
) {
    fun appsChanged() {
        jdbc.query("SELECT pg_notify('gscode_access_changed', 'apps')") { _, _ -> Unit }
    }
}
