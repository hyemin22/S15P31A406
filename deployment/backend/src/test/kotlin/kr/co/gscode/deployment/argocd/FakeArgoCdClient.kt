package kr.co.gscode.deployment.argocd

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** 테스트용 Argo CD입니다. 테스트가 넣어 둔 Application 상태를 돌려주고, 새로 고침 요청을 기록합니다. 기본은 꺼져 있습니다. */
class FakeArgoCdClient : ArgoCdClient {
    var enabled = false
    val applications = ConcurrentHashMap<String, ArgoApplication>()
    val refreshed = CopyOnWriteArrayList<String>()

    fun reset() {
        enabled = false
        applications.clear()
        refreshed.clear()
    }

    override val isEnabled: Boolean
        get() = enabled

    override fun findApplication(name: String): ArgoApplication? = applications[name]

    override fun refresh(name: String) {
        refreshed.add(name)
    }
}

@TestConfiguration(proxyBeanMethods = false)
class FakeArgoCdConfiguration {
    @Bean
    @Primary
    fun fakeArgoCdClient(): FakeArgoCdClient = FakeArgoCdClient()
}
