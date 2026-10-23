package kr.co.gscode.management.global.leader

import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

/**
 * PostgreSQL advisory lock으로 리더를 뽑습니다(기능 명세서 0.7, 10/20 팀 결정).
 * 운영 관리는 1대로 띄우므로 평소에는 그 대가 리더입니다. 배포를 교체할 때(RollingUpdate) 새 인스턴스가 먼저 떠서 옛 인스턴스와 잠깐 겹치는데,
 * 새 인스턴스는 옛 인스턴스가 내려가며 잠금을 놓을 때까지 리더가 아니어서 헬스체크·배치·작업 실행이 두 번 돌지 않습니다.
 *
 * - 정해진 키([LeaderElectionProperties.lockKey])로 `pg_try_advisory_lock`을 잡은 인스턴스가 리더입니다.
 *   advisory lock은 DB 세션에 붙으므로, 커넥션 풀과 따로 전용 연결 하나를 열어 두고 그 연결로 잠금을 유지합니다.
 * - [refresh]가 확인 주기(`gscode.leader.check-interval`)마다 연결이 살아 있는지 보고, 리더가 아니면 잠금을 다시 시도합니다.
 * - 연결이 끊기면 바로 리더가 아닌 것으로 바꾸고 다시 연결합니다. 리더 인스턴스가 죽거나 내려가면 세션이 끝나 잠금이 풀리고,
 *   다른 인스턴스가 다음 확인 때 이어받습니다.
 * - [isLeader]는 DB를 부르지 않고 마지막 확인 결과를 돌려줍니다. 그래서 잠금을 잃은 뒤 다음 확인까지(최대 한 주기) 리더로 남을 수 있고,
 *   리더에서 도는 작업은 다시 실행해도 안전하게 만듭니다(작업 실행기의 정합화).
 */
@Component
class AdvisoryLockLeaderElection(
    private val connectionDetails: JdbcConnectionDetails,
    private val properties: LeaderElectionProperties,
) : LeaderElection {
    private val log = LoggerFactory.getLogger(javaClass)

    @Volatile
    private var leader = false

    private var connection: Connection? = null

    override fun isLeader(): Boolean = leader

    /** 잠금 연결을 확인하고, 리더가 아니면 잠금을 시도한다. */
    @Scheduled(fixedDelayString = "\${gscode.leader.check-interval}")
    @Synchronized
    fun refresh() {
        try {
            val current = connection?.takeIf { it.isValid(VALID_TIMEOUT_SECONDS) } ?: reconnect()
            if (!leader && tryLock(current)) {
                leader = true
                log.info("리더가 되었습니다. lockKey={}", properties.lockKey)
            }
        } catch (e: SQLException) {
            log.warn("리더 잠금을 확인하지 못했습니다. 다음 확인 때 다시 시도합니다. reason={}", e.message)
            stepDown()
        }
    }

    /** 내려갈 때 연결을 닫아 잠금을 놓는다. 다른 인스턴스가 다음 확인 때 이어받는다. */
    @PreDestroy
    @Synchronized
    fun close() {
        stepDown()
    }

    // 연결이 없거나 끊겼으면 리더에서 물러나고 새로 연결한다. 끊긴 세션의 잠금은 이미 풀렸다.
    private fun reconnect(): Connection {
        stepDown()
        return DriverManager
            .getConnection(connectionDetails.jdbcUrl, connectionDetails.username, connectionDetails.password)
            .also { connection = it }
    }

    private fun tryLock(connection: Connection): Boolean =
        connection.prepareStatement("SELECT pg_try_advisory_lock(?)").use { statement ->
            statement.setLong(1, properties.lockKey)
            statement.executeQuery().use { it.next() && it.getBoolean(1) }
        }

    private fun stepDown() {
        if (leader) log.warn("리더에서 물러납니다. lockKey={}", properties.lockKey)
        leader = false
        try {
            connection?.close()
        } catch (e: SQLException) {
            log.debug("리더 잠금 연결을 닫지 못했습니다. reason={}", e.message)
        }
        connection = null
    }

    private companion object {
        /** 연결 확인(`isValid`) 제한 시간(초) */
        const val VALID_TIMEOUT_SECONDS = 2
    }
}
