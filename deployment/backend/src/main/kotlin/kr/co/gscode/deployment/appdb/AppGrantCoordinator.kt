package kr.co.gscode.deployment.appdb

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

/** 승인·중단·롤백과 권한 동기화를 같은 앱 행 잠금으로 직렬화한다. */
@Component
class AppGrantCoordinator(
    jdbc: JdbcTemplate,
    manager: PlatformTransactionManager,
) {
    private val jdbc = jdbc
    private val tx = TransactionTemplate(manager)
    private val independent = TransactionTemplate(manager).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }

    private val detached = TransactionTemplate(manager).apply { propagationBehavior = TransactionDefinition.PROPAGATION_NOT_SUPPORTED }

    /** 앱 행 잠금은 바깥 트랜잭션에서 유지하고 물리 DB 정리의 완료 기록은 단계마다 커밋한다. */
    fun withoutTransaction(action: () -> Unit) {
        detached.executeWithoutResult { action() }
    }

    fun independently(action: () -> Unit) {
        independent.executeWithoutResult { action() }
    }

    fun sync(
        appId: Long,
        action: () -> Unit,
    ) {
        tx.executeWithoutResult {
            val status =
                jdbc
                    .queryForList(
                        "SELECT status::text FROM app WHERE app_id = ? FOR UPDATE",
                        String::class.java,
                        appId,
                    ).singleOrNull()
            if (status !in setOf("DEVELOPING", "OPERATING")) return@executeWithoutResult
            val busy =
                jdbc.queryForObject(
                    "SELECT ops_app_current_operation(?) IS NOT NULL OR EXISTS " +
                        "(SELECT 1 FROM publish_request WHERE app_id = ? AND status = 'PROMOTING') " +
                        "OR EXISTS (SELECT 1 FROM app_rollback WHERE app_id = ? AND status = 'IN_PROGRESS')",
                    Boolean::class.java,
                    appId,
                    appId,
                    appId,
                ) == true
            if (!busy) action()
        }
    }
}
