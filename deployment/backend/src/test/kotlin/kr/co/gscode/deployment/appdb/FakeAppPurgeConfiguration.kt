package kr.co.gscode.deployment.appdb

import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.deployment.staticfile.StaticFileProperties
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.JdbcTemplate
import tools.jackson.databind.json.JsonMapper

@TestConfiguration(proxyBeanMethods = false)
class FakeAppPurgeConfiguration {
    @Bean
    @Primary
    fun fakeAppPurgeResources(
        jdbc: JdbcTemplate,
        json: JsonMapper,
    ): AppPurgeResources =
        object : AppPurgeResources(AppDbProperties(), jdbc, json, StaticFileProperties(), RuleStorageProperties(), "") {
            override fun protect(
                appId: Long,
                images: List<String>,
            ) = Unit

            override fun removeNamespace(appId: Long) = Unit

            override fun removeArtifacts(
                appId: Long,
                images: List<String>,
            ) = Unit

            override fun removeFiles(
                appId: Long,
                jobName: String,
            ) = Unit
        }
}
