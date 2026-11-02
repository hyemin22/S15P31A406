package kr.co.gscode.deployment.appdb

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate

/**
 * 앱 DB 용량 관리(ADR 0035 13절)입니다. 실제 크기가 아니라 DB마다 한도(500MB)를 예약한 것으로 셉니다.
 *
 * 1. 예약: `(지우지 않은 앱 DB 수 + 새로 만들 수) × 500MB ≤ 앱 몫 20GB`(최대 40개)
 * 2. 실제 남은 공간: `FreeStorageSpace − 새로 만들 수 × 500MB ≥ 플랫폼 예약 10GB`. 읽지 못하면 만들지 않습니다.
 *
 * [check]는 요청 단계의 1차 차단(잠금 없음), [reserve]는 `CREATE DATABASE` 직전의 2차 차단(advisory lock + `CREATING` 행)입니다.
 */
class AppDbCapacity(
    private val jdbc: JdbcTemplate,
    private val transactions: TransactionTemplate,
    private val repository: AppDatabaseRepository,
    private val probe: FreeStorageProbe,
    private val capacity: AppDbProperties.Capacity,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 1차 차단: 모자라면 ERR-ADB-01, 남은 공간을 읽지 못하면 ERR-COMMON-07입니다. */
    fun check(newDatabases: Int = 1) {
        require(newDatabases > 0) { "새로 만들 앱 DB 수는 1 이상이어야 합니다." }
        evaluate(newDatabases)
    }

    /**
     * 2차 차단: 플랫폼 DB에서 advisory lock을 잡고 다시 계산한 뒤, 통과하면 같은 트랜잭션에서 `CREATING` 행을 넣어 예약합니다.
     * 배포 플랫폼 pod 여럿이 동시에 만들어도 합이 앱 몫을 넘지 않습니다.
     */
    fun reserve(
        appId: Long,
        env: AppDbEnv,
        deploymentId: String?,
        publishRequestId: Long?,
    ): AppDatabase =
        checkNotNull(
            transactions.execute {
                jdbc.execute("SELECT pg_advisory_xact_lock($RESERVE_LOCK_KEY)")
                evaluate(1)
                repository.insertCreating(appId, env, deploymentId, publishRequestId)
            },
        ).also { log.info("앱 DB 몫을 예약했습니다. appId={} env={} database={}", appId, env, it.name) }

    private fun evaluate(newDatabases: Int) {
        val reserved = repository.countReserved()
        val perDatabase = capacity.perDatabase.toBytes()
        if ((reserved + newDatabases) > capacity.maxDatabases) {
            log.warn("앱 DB 예약이 앱 몫을 넘습니다. reserved={} new={} max={}", reserved, newDatabases, capacity.maxDatabases)
            throw BusinessException(ErrorCode.APP_DB_SPACE_EXHAUSTED)
        }
        val free =
            try {
                probe.freeBytes()
            } catch (e: Exception) {
                log.error("RDS 남은 공간을 읽지 못해 앱 DB를 만들지 않습니다. exception={} message={}", e.javaClass.simpleName, e.message)
                throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
            } ?: return
        if (free - newDatabases * perDatabase < capacity.platformReserve.toBytes()) {
            log.warn("RDS 남은 공간이 플랫폼 예약보다 적습니다. freeBytes={} new={}", free, newDatabases)
            throw BusinessException(ErrorCode.APP_DB_SPACE_EXHAUSTED)
        }
    }

    /** 중단 전 DB 이름을 유지하며 공간을 다시 예약한다. 재시도 시 이미 예약된 DB는 중복 계산하지 않는다. */
    fun reserveDropped(id: Long): AppDatabase =
        checkNotNull(
            transactions.execute {
                jdbc.execute("SELECT pg_advisory_xact_lock($RESERVE_LOCK_KEY)")
                val target = repository.get(id)
                if (target.status != AppDatabaseStatus.DROPPED) return@execute target
                evaluate(1)
                repository.reserveDropped(id)
            },
        )

    companion object {
        /** 앱 DB 예약용 advisory lock 키("GSADBRSV")입니다. 플랫폼 DB에서 이 용도로만 씁니다. */
        const val RESERVE_LOCK_KEY = 0x47534144_42525356L
    }
}
