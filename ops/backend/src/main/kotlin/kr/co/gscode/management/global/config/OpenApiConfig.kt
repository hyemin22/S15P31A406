package kr.co.gscode.management.global.config

import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.info.Info
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class OpenApiConfig {
    @Bean
    fun opsOpenApi(): OpenAPI =
        OpenAPI().info(
            Info()
                .title("GSCode 운영 관리 API")
                .description("서비스 모니터링, 활용도 분석, 비활성 서비스 Lifecycle 관리 API")
                .version("v1"),
        )
}
