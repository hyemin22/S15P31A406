package kr.co.gscode.deployment.applog

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.manifest.RouteEnv
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.time.OffsetDateTime
import java.util.concurrent.CopyOnWriteArrayList

/** 테스트용 운영 관리 앱 로그입니다. 테스트가 넣어 둔 로그를 돌려주고 받은 조회 조건을 기록합니다. [failure]를 정하면 그 오류로 실패합니다. */
class FakeAppLogClient : AppLogClient {
    data class Request(
        val projectId: Long,
        val env: RouteEnv,
        val range: AppLogRange,
        val level: AppLogLevelFilter,
        val limit: Int,
    )

    val requests = CopyOnWriteArrayList<Request>()

    @Volatile
    var lines: List<OpsAppLogLine> = emptyList()

    @Volatile
    var counts: Map<AppLogLevel, Long> = emptyMap()

    @Volatile
    var failure: ErrorCode? = null

    fun reset() {
        requests.clear()
        lines = emptyList()
        counts = emptyMap()
        failure = null
    }

    override fun fetch(
        projectId: Long,
        env: RouteEnv,
        range: AppLogRange,
        level: AppLogLevelFilter,
        limit: Int,
    ): OpsAppLogs {
        requests += Request(projectId, env, range, level, limit)
        failure?.let { throw BusinessException(it) }
        return OpsAppLogs(IMAGE, FROM, TO, counts, lines.take(limit), lines.size > limit)
    }

    companion object {
        const val IMAGE = "registry.example/apps/sales@sha256:abc"
        val FROM: OffsetDateTime = OffsetDateTime.parse("2026-10-27T10:00:00+09:00")
        val TO: OffsetDateTime = OffsetDateTime.parse("2026-10-28T10:00:00+09:00")
    }
}

@TestConfiguration(proxyBeanMethods = false)
class FakeAppLogConfiguration {
    @Bean
    @Primary
    fun fakeAppLogClient(): FakeAppLogClient = FakeAppLogClient()
}
