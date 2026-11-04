package kr.co.gscode.deployment.jenkins

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** 통합 테스트용 Jenkins입니다. 실행 요청을 기록하고, 테스트가 넣어 둔 실행을 앱 Job과 배포 ID로 돌려줍니다. */
class FakeJenkinsClient : JenkinsClient {
    val triggered = CopyOnWriteArrayList<PipelineTriggerRequest>()

    /** 썸네일 촬영 Job 실행 요청입니다(Job 이름, 파라미터). */
    val captures = CopyOnWriteArrayList<Pair<String, ThumbnailCaptureTrigger>>()

    @Volatile
    var failOnCapture = false

    /** 보안 검사 Job 실행 요청입니다(Job 이름, 파라미터). */
    val securityScans = CopyOnWriteArrayList<Pair<String, SecurityScanTrigger>>()

    @Volatile
    var failOnSecurityScan = false
    private val runs = ConcurrentHashMap<Pair<String, String>, PipelineRun>()
    private val logs = ConcurrentHashMap<Pair<String, String>, BuildLog>()

    /** 멈춘 실행(앱 Job, 배포 ID)입니다. 멈추면 그 실행의 상태를 취소로 바꿉니다. */
    val canceled = CopyOnWriteArrayList<Pair<String, String>>()

    /** 받은 최대 바이트 수입니다. */
    var lastLogMaxBytes: Int? = null

    fun reset() {
        triggered.clear()
        runs.clear()
        captures.clear()
        failOnCapture = false
        securityScans.clear()
        failOnSecurityScan = false
        logs.clear()
        canceled.clear()
        lastLogMaxBytes = null
    }

    fun putLog(
        appJob: String,
        requestId: String,
        log: BuildLog,
    ) {
        logs[appJob to requestId] = log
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

    override fun triggerThumbnailCapture(
        job: String,
        request: ThumbnailCaptureTrigger,
    ) {
        if (failOnCapture) {
            throw kr.co.gscode.deployment.global.error
                .BusinessException(kr.co.gscode.deployment.global.error.ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
        captures.add(job to request)
    }

    override fun triggerSecurityScan(
        job: String,
        request: SecurityScanTrigger,
    ) {
        if (failOnSecurityScan) {
            throw kr.co.gscode.deployment.global.error
                .BusinessException(kr.co.gscode.deployment.global.error.ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
        securityScans.add(job to request)
    }

    override fun findRun(
        appJob: String,
        requestId: String,
    ): PipelineRun? = runs[appJob to requestId]

    override fun readLog(
        appJob: String,
        requestId: String,
        maxBytes: Int,
    ): BuildLog? {
        lastLogMaxBytes = maxBytes
        return logs[appJob to requestId]
    }

    override fun stopAppPipelines(appJob: String) {
        runs.keys.filter { it.first == appJob }.forEach { cancelRun(it.first, it.second) }
    }

    override fun deleteAppJob(appJob: String) {
        stopAppPipelines(appJob)
    }

    override fun cancelRun(
        appJob: String,
        requestId: String,
    ): Boolean {
        val run = runs[appJob to requestId] ?: return false
        if (run.status != PipelineStatus.QUEUED && run.status != PipelineStatus.IN_PROGRESS) return false
        canceled.add(appJob to requestId)
        runs[appJob to requestId] = run.copy(status = PipelineStatus.CANCELED)
        return true
    }
}

@TestConfiguration(proxyBeanMethods = false)
class FakeJenkinsConfiguration {
    @Bean
    @Primary
    fun fakeJenkinsClient(): FakeJenkinsClient = FakeJenkinsClient()
}
