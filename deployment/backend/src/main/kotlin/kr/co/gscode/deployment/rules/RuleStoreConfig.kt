package kr.co.gscode.deployment.rules

import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.common.rules.S3RuleStore
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** 배포 백엔드는 CI가 올린 지금 규칙(`rules/`)을 읽기만 합니다(ADR 0040). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RuleStorageProperties::class)
class RuleStoreConfig {
    @Bean
    fun ruleStore(properties: RuleStorageProperties) = S3RuleStore(properties)
}
