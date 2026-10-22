package kr.co.gscode.deployment.argocd

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException

/**
 * Argo CD REST API 구현입니다. 토큰은 Bearer 헤더로 보냅니다.
 * [restClientBuilder]는 테스트에서 MockRestServiceServer에 연결한 builder를 넣을 때만 지정합니다.
 */
@Component
class RestArgoCdClient(
    private val properties: ArgoCdProperties,
    restClientBuilder: RestClient.Builder = RestClient.builder(),
) : ArgoCdClient {
    private val log = LoggerFactory.getLogger(javaClass)

    private val restClient: RestClient =
        restClientBuilder
            .baseUrl("${properties.baseUrl.trimEnd('/')}/api/v1")
            .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer ${properties.token}")
            .build()

    override val isEnabled: Boolean
        get() = properties.isConfigured

    override fun findApplication(name: String): ArgoApplication? {
        if (!isEnabled) {
            log.error("Argo CD 연동 설정(ARGOCD_BASE_URL, ARGOCD_TOKEN)이 없습니다.")
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
        return try {
            restClient
                .get()
                .uri("/applications/{name}", name)
                .exchange { _, response ->
                    when {
                        response.statusCode.is2xxSuccessful -> response.bodyTo(ApplicationBody::class.java)?.toApplication()
                        // Argo CD는 없는 Application에도 권한이 없을 때처럼 403을 줍니다.
                        response.statusCode.value() == HttpStatus.NOT_FOUND.value() ||
                            response.statusCode.value() == HttpStatus.FORBIDDEN.value() -> null
                        else -> {
                            log.error("Argo CD Application 조회 실패: HTTP {}", response.statusCode.value())
                            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
                        }
                    }
                }
        } catch (e: RestClientException) {
            log.error("Argo CD 호출 실패", e)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
    }

    override fun refresh(name: String) {
        if (!isEnabled) return
        try {
            restClient
                .get()
                .uri("/applications/{name}?refresh=normal", name)
                .exchange { _, response ->
                    val status = response.statusCode.value()
                    when {
                        response.statusCode.is2xxSuccessful -> Unit
                        // 앱의 첫 배포에서는 ApplicationSet이 아직 Application을 만들지 않았습니다. Argo CD는 없는 Application에 403을 줍니다.
                        status == HttpStatus.NOT_FOUND.value() || status == HttpStatus.FORBIDDEN.value() ->
                            log.info("Argo CD Application이 아직 없어 새로 고침을 건너뜁니다: {}", name)
                        else -> log.warn("Argo CD Application 새로 고침 실패: {} HTTP {}", name, status)
                    }
                }
        } catch (e: RestClientException) {
            log.warn("Argo CD Application 새로 고침 실패: {}", name, e)
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class ApplicationBody(
        val status: Status? = null,
    ) {
        fun toApplication() = ArgoApplication(status?.sync?.status, status?.sync?.revision, status?.health?.status)

        @JsonIgnoreProperties(ignoreUnknown = true)
        data class Status(
            val sync: Sync? = null,
            val health: Health? = null,
        )

        @JsonIgnoreProperties(ignoreUnknown = true)
        data class Sync(
            val status: String? = null,
            val revision: String? = null,
        )

        @JsonIgnoreProperties(ignoreUnknown = true)
        data class Health(
            val status: String? = null,
        )
    }
}
