package kr.co.gscode.management.lifecycle.backup

import kr.co.gscode.management.global.fake.FakeImplementation
import kr.co.gscode.management.lifecycle.domain.BackupTarget
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/**
 * 기본 로컬 모드의 가짜 백업. 실제 공용 DB 백업은 OPS_BACKUP_MODE=shared-db로 선택한다.
 * 이 구현은 덤프·업로드 없이 키만 만들어 기억한다.
 */
@Component
@ConditionalOnProperty(prefix = "gscode.backup", name = ["mode"], havingValue = "fake", matchIfMissing = true)
@FakeImplementation("S15P31A406-126 실제 백업")
class FakeAppBackup(
    private val clock: Clock,
) : AppBackup {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 시작 기록 ID → 백업 키. */
    private val backups = ConcurrentHashMap<Long, String>()

    override fun precheck(
        appId: Long,
        target: BackupTarget,
    ) = Unit

    override fun backup(
        operation: RunningOperation,
        target: BackupTarget,
    ): String =
        backups.computeIfAbsent(operation.startedEventId) {
            log.warn("[가짜 백업] 실제로 백업하지 않고 키만 만듭니다. appId={}, target={}", operation.appId, target)
            "backup/${operation.appId}/${KEY_TIME.withZone(clock.zone).format(clock.instant())}.dump"
        }

    override fun findBackup(operation: RunningOperation): String? = backups[operation.startedEventId]

    override fun precheckRestore(
        appId: Long,
        key: String,
        target: BackupTarget,
    ) = Unit

    override fun restore(
        appId: Long,
        key: String,
        target: BackupTarget,
    ) {
        log.warn("[가짜 백업] 실제로 되살리지 않습니다. appId={}, key={}", appId, key)
    }

    private companion object {
        val KEY_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
    }
}
