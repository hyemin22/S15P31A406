package kr.co.gscode.auth.appaccess.repository

import kr.co.gscode.auth.appaccess.service.AppAccessRecord
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.ZoneOffset
import javax.sql.DataSource

@Repository
class AppDailyAccessRepository(
    dataSource: DataSource,
    transactions: PlatformTransactionManager,
) {
    private val jdbc = JdbcTemplate(dataSource).apply { queryTimeout = 2 }
    private val writes =
        TransactionTemplate(transactions).apply {
            timeout = 3
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }

    fun upsert(record: AppAccessRecord) {
        writes.executeWithoutResult {
            jdbc.update(
                """
                INSERT INTO app_daily_access (app_id, env, access_date, member_id, last_accessed_at)
                VALUES (?, ?::app_env, ?, ?, ?)
                ON CONFLICT (app_id, env, access_date, member_id)
                DO UPDATE SET last_accessed_at = GREATEST(app_daily_access.last_accessed_at, EXCLUDED.last_accessed_at)
                """.trimIndent(),
                record.access.appId,
                record.access.environment.name,
                record.accessDate,
                record.access.memberId,
                record.accessedAt.atOffset(ZoneOffset.UTC),
            )
        }
    }
}
