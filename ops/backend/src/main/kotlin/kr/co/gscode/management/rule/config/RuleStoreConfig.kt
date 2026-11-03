package kr.co.gscode.management.rule.config

import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.common.rules.S3RuleStore
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * 개발 규칙 저장소(S3, 로컬은 SeaweedFS)입니다. 배포 플랫폼이 읽는 버킷의 `rules/`를 읽기만 합니다(ADR 0040).
 * 버킷(`RULES_BUCKET`)을 비우면 기동은 하고 규칙 조회 API만 502로 답합니다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RuleStorageProperties::class)
class RuleStoreConfig {
    @Bean
    fun ruleStore(properties: RuleStorageProperties) = S3RuleStore(properties)
}
