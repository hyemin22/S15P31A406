package kr.co.gscode.management.rule.config

import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.common.rules.S3RuleStore
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * 개발 규칙 묶음 저장소(S3, 로컬은 SeaweedFS)입니다. 배포 플랫폼이 읽는 버킷과 같은 버킷에 씁니다(ADR 0025).
 * 버킷(`RULES_BUCKET`)을 비우면 기동은 하고 규칙 관리 API만 502로 답합니다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RuleStorageProperties::class)
class RuleStoreConfig {
    @Bean
    fun ruleStore(properties: RuleStorageProperties) = S3RuleStore(properties)
}
