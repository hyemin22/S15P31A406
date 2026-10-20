package kr.co.gscode.management.global.config

import io.swagger.v3.oas.models.Components
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.info.Info
import io.swagger.v3.oas.models.security.SecurityRequirement
import io.swagger.v3.oas.models.security.SecurityScheme
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** Swagger UI의 Authorize에 인증 서버에서 받은 액세스 토큰을 넣으면 요청에 Bearer 헤더가 붙습니다. */
@Configuration(proxyBeanMethods = false)
class OpenApiConfig {
    @Bean
    fun opsOpenApi(): OpenAPI =
        OpenAPI()
            .info(
                Info()
                    .title("GSCode 운영 관리 API")
                    .description("서비스 모니터링, 활용도 분석, 비활성 서비스 Lifecycle 관리 API")
                    .version("v1"),
            ).components(
                Components().addSecuritySchemes(
                    BEARER_AUTH,
                    SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description("인증 서버가 발급한 플랫폼 액세스 JWT"),
                ),
            ).addSecurityItem(SecurityRequirement().addList(BEARER_AUTH))

    companion object {
        const val BEARER_AUTH = "bearerAuth"
    }
}
