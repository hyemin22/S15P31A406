package kr.co.gscode.deployment.jenkins

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** 통합 테스트용 Jenkins입니다. 실행 요청을 기록하고, 테스트가 넣어 둔 실행을 앱 Job과 배포 ID로 돌려줍니다. */
class FakeJenkinsClient : JenkinsClient {
    val triggered = CopyOnWriteArrayList<PipelineTriggerRequest>()
    private val runs = ConcurrentHashMap<Pair<String, String>, PipelineRun>()

    fun reset() {
        triggered.clear()
        runs.clear()
    }

    fun putRun(
        appJob: String,
        requestId: String,
        run: PipelineRun,
    ) {
        runs[appJob to requestId] = run
    }

    override fun triggerPipeline(request: PipelineTriggerRequest): QueuedPipeline {
        triggered.add(request)
        return QueuedPipeline(request.requestId, triggered.size.toLong())
    }

    override fun findRun(
        appJob: String,
        requestId: String,
    ): PipelineRun? = runs[appJob to requestId]
}

@TestConfiguration(proxyBeanMethods = false)
class FakeJenkinsConfiguration {
    @Bean
    @Primary
    fun fakeJenkinsClient(): FakeJenkinsClient = FakeJenkinsClient()
}
