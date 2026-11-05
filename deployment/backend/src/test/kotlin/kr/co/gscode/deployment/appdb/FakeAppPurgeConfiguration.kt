package kr.co.gscode.deployment.appdb

import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.deployment.staticfile.StaticFileProperties
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.JdbcTemplate
import software.amazon.awssdk.services.ecr.EcrClient
import tools.jackson.databind.json.JsonMapper

@TestConfiguration(proxyBeanMethods = false)
class FakeAppPurgeConfiguration {
    @Bean
    @Primary
    fun fakeAppPurgeResources(
        jdbc: JdbcTemplate,
        json: JsonMapper,
        testEcr: ObjectProvider<EcrClient>,
    ): AppPurgeResources =
        object : AppPurgeResources(AppDbProperties(), jdbc, json, StaticFileProperties(), RuleStorageProperties(), "") {
            // 이미지 저장소 삭제(removeImages)는 테스트가 등록한 가짜 ECR로만 부른다. 없으면 실제 AWS를 부르지 않고 실패한다.
            override val ecr: EcrClient by lazy { checkNotNull(testEcr.ifAvailable) { "테스트 ECR이 없습니다" } }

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
