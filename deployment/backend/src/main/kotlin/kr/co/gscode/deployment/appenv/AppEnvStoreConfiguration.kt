package kr.co.gscode.deployment.appenv

import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import tools.jackson.databind.json.JsonMapper

/** 설정에 따라 앱 환경 변수 저장소를 고릅니다. 운영은 Parameter Store, 로컬 E2E는 kubectl, 둘 다 없으면 꺼 둡니다. */
@Configuration(proxyBeanMethods = false)
class AppEnvStoreConfiguration {
    private val log = LoggerFactory.getLogger(javaClass)

    @Bean
    fun appEnvStore(
        properties: AppEnvProperties,
        jsonMapper: JsonMapper,
    ): AppEnvStore =
        when {
            properties.ssmPrefix.isNotEmpty() -> {
                log.info("앱 환경 변수를 Parameter Store에 둡니다. prefix={}", properties.ssmPrefix)
                SsmAppEnvStore(properties.ssmPrefix) { SsmAppEnvStore.createClient(properties.region) }
            }
            properties.kubeContext.isNotEmpty() -> {
                log.info("앱 환경 변수를 로컬 Kubernetes Secret에 둡니다. context={}", properties.kubeContext)
                KubectlAppEnvStore(properties.kubeContext, jsonMapper, ProcessKubectlRunner(properties.kubectl))
            }
            else -> {
                log.info("앱 환경 변수 저장소 설정이 없어 환경 변수 기능을 끕니다.")
                DisabledAppEnvStore
            }
        }
}
