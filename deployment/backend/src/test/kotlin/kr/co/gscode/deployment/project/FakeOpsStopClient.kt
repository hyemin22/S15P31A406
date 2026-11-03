package kr.co.gscode.deployment.project

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.project.service.OpsStopClient
import kr.co.gscode.deployment.project.service.OpsStopStarted
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.time.OffsetDateTime
import java.util.concurrent.CopyOnWriteArrayList

/** 테스트용 운영 관리 운영 중지(INT-14)입니다. 받은 요청을 기록하고, [failure]를 정하면 그 오류로 실패합니다. */
class FakeOpsStopClient : OpsStopClient {
    data class Request(
        val projectId: Long,
        val actorId: Long,
        val reason: String,
    )

    val requests = CopyOnWriteArrayList<Request>()

    @Volatile
    var failure: ErrorCode? = null

    fun reset() {
        requests.clear()
        failure = null
    }

    override fun stop(
        projectId: Long,
        actorId: Long,
        reason: String,
    ): OpsStopStarted {
        requests += Request(projectId, actorId, reason)
        failure?.let { throw BusinessException(it) }
        return OpsStopStarted(EVENT_ID, STARTED_AT)
    }

    companion object {
        const val EVENT_ID = 41L
        val STARTED_AT: OffsetDateTime = OffsetDateTime.parse("2026-11-03T10:00:00+09:00")
    }
}

@TestConfiguration(proxyBeanMethods = false)
class FakeOpsStopConfiguration {
    @Bean
    @Primary
    fun fakeOpsStopClient(): FakeOpsStopClient = FakeOpsStopClient()
}
