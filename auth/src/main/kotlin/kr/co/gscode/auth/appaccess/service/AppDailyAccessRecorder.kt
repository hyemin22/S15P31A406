package kr.co.gscode.auth.appaccess.service

import kr.co.gscode.auth.appaccess.repository.AppDailyAccessRepository
import kr.co.gscode.auth.appaccess.repository.RedisDailyAccessGate
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.UUID
import java.util.concurrent.Executor

@Service
class AppDailyAccessRecorder(
    private val records: AppDailyAccessRepository,
    private val gate: RedisDailyAccessGate,
    @param:Qualifier("appAccessRecordExecutor") private val executor: Executor,
    private val clock: Clock,
    private val collectionHealth: AccessCollectionHealth? = null,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun record(access: AuthorizedAppAccess) {
        try {
            val record = AppAccessRecord(access, clock.instant())
            executor.execute { persist(record) }
        } catch (failure: RuntimeException) {
            collectionHealth?.failed()
            // 큐 포화·종료 중에도 허용한 인증 결과를 바꾸지 않습니다. 자격 증명·개인정보는 남기지 않습니다.
            log.warn("앱 접속 기록 작업을 제출하지 못했습니다. reason={}", failure.javaClass.simpleName)
        }
    }

    private fun persist(record: AppAccessRecord) {
        val token = UUID.randomUUID().toString()
        var acquired = false
        try {
            acquired = gate.acquire(record, token)
            if (acquired) records.upsert(record)
        } catch (failure: RuntimeException) {
            collectionHealth?.failed()
            log.warn("앱 접속 기록에 실패했습니다. reason={}", failure.javaClass.simpleName)
            if (acquired) {
                try {
                    // 자신의 제한 키만 해제해 다음 접속이 재시도하게 합니다. 다른 서버의 키는 지우지 않습니다.
                    gate.release(record, token)
                } catch (releaseFailure: RuntimeException) {
                    log.warn("앱 접속 기록 제한 키 해제에 실패했습니다. TTL 후 재시도합니다. reason={}", releaseFailure.javaClass.simpleName)
                }
            }
        }
    }
}
