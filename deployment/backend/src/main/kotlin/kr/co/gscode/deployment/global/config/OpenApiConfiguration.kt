package kr.co.gscode.deployment.global.config

import io.swagger.v3.oas.models.Components
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.info.Info
import io.swagger.v3.oas.models.security.SecurityRequirement
import io.swagger.v3.oas.models.security.SecurityScheme
import kr.co.gscode.deployment.webhook.WebhookTokenInterceptor
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * API 문서(Swagger UI)입니다. 모든 API에 플랫폼 JWT(Bearer)를 요구하고, 웹훅은 시크릿 토큰 헤더로 따로 표시합니다.
 * Swagger UI의 Authorize에 인증 서버에서 받은 액세스 토큰을 넣으면 요청에 Bearer 헤더가 붙습니다.
 */
@Configuration(proxyBeanMethods = false)
class OpenApiConfiguration {
    @Bean
    fun deploymentOpenApi(): OpenAPI =
        OpenAPI()
            .info(Info().title("GSCode 배포 플랫폼 API").version("v1"))
            .components(
                Components()
                    .addSecuritySchemes(
                        BEARER_AUTH,
                        SecurityScheme()
                            .type(SecurityScheme.Type.HTTP)
                            .scheme("bearer")
                            .bearerFormat("JWT")
                            .description("인증 서버가 발급한 플랫폼 액세스 JWT"),
                    ).addSecuritySchemes(
                        WEBHOOK_TOKEN,
                        SecurityScheme()
                            .type(SecurityScheme.Type.APIKEY)
                            .`in`(SecurityScheme.In.HEADER)
                            .name(WebhookTokenInterceptor.TOKEN_HEADER)
                            .description("웹훅 시크릿 토큰"),
                    ),
            ).addSecurityItem(SecurityRequirement().addList(BEARER_AUTH))

    companion object {
        const val BEARER_AUTH = "bearerAuth"
        const val WEBHOOK_TOKEN = "webhookToken"
    }
}
