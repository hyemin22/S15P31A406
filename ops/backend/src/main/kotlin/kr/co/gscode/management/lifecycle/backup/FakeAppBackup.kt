package kr.co.gscode.management.lifecycle.backup

import kr.co.gscode.management.global.fake.FakeImplementation
import kr.co.gscode.management.lifecycle.domain.BackupTarget
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/**
 * 실제 백업(S15P31A406-126)이 생기기 전까지 쓰는 가짜. 덤프·업로드 없이 키만 만들어 기억한다. 실제 구현을 만들면 지운다.
 */
@Component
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

    override fun tagDisposed(appId: Long) {
        log.warn("[가짜 백업] 백업에 폐기 태그를 달지 않습니다. appId={}", appId)
    }

    private companion object {
        val KEY_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
    }
}
