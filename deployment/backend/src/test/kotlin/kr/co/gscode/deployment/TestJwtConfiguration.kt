package kr.co.gscode.deployment

import kr.co.gscode.common.auth.TestPlatformJwts
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.test.context.DynamicPropertyRegistrar

/** 테스트용 RSA 공개키(실행할 때마다 새로 만든 키)로 플랫폼 JWT를 검증하게 합니다. 발급자·대상은 application-test.yaml에 있습니다. */
@TestConfiguration(proxyBeanMethods = false)
class TestJwtConfiguration {
    @Bean
    fun platformJwtPublicKey() =
        DynamicPropertyRegistrar { registry ->
            registry.add("gscode.auth.jwt.public-key-location") { TestPlatformJwts.publicKeyLocation }
        }
}
