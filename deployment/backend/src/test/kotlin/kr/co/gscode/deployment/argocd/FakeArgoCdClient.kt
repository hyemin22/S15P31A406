package kr.co.gscode.deployment.argocd

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 테스트용 Argo CD입니다. 테스트가 넣어 둔 Application 상태를 돌려주고, 새로 고침 요청을 기록합니다. 기본은 꺼져 있습니다.
 * Job 컨테이너 상태([jobContainers], 키 `<Application>/<Job>/<컨테이너>`), pod 로그([logs], 키 pod 이름),
 * 앱 pod 문제([podProblems], 키 Application 이름)도 넣어 둘 수 있습니다.
 */
class FakeArgoCdClient : ArgoCdClient {
    var enabled = false
    val applications = ConcurrentHashMap<String, ArgoApplication>()
    val refreshed = CopyOnWriteArrayList<String>()
    val jobContainers = ConcurrentHashMap<String, JobContainerState>()
    val logs = ConcurrentHashMap<String, String>()
    val podProblems = ConcurrentHashMap<String, List<PodProblem>>()

    fun reset() {
        enabled = false
        applications.clear()
        refreshed.clear()
        jobContainers.clear()
        logs.clear()
        podProblems.clear()
    }

    override val isEnabled: Boolean
        get() = enabled

    override fun findApplication(name: String): ArgoApplication? = applications[name]

    override fun refresh(name: String) {
        refreshed.add(name)
    }

    override fun findJobContainer(
        application: String,
        jobName: String,
        container: String,
    ): JobContainerState? = jobContainers["$application/$jobName/$container"]

    override fun findPodProblems(application: String): List<PodProblem> = podProblems[application].orEmpty()

    override fun readLogs(
        application: String,
        namespace: String,
        podName: String,
        container: String,
        tailLines: Int,
    ): String? = logs[podName]
}

@TestConfiguration(proxyBeanMethods = false)
class FakeArgoCdConfiguration {
    @Bean
    @Primary
    fun fakeArgoCdClient(): FakeArgoCdClient = FakeArgoCdClient()
}
