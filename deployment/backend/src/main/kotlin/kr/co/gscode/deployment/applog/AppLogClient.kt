package kr.co.gscode.deployment.applog

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.manifest.RouteEnv
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.http.HttpHeaders
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import java.time.Duration

/**
 * 운영 관리 내부 API를 부를 설정입니다(`gscode.ops.*`, ADR 0036).
 *
 * @property url 운영 관리 백엔드 주소. 운영은 클러스터 안 주소(`http://ops-backend:8080`)입니다.
 * @property internalToken 인증 서버가 발급한 배포 플랫폼 내부 호출 JWT(용도 `DEPLOYMENT_OPS_INTERNAL`, 비밀값)
 */
@ConfigurationProperties("gscode.ops")
data class OpsApiProperties(
    val url: String = "",
    val internalToken: String = "",
) {
    val isConfigured: Boolean get() = url.isNotBlank() && internalToken.isNotBlank()

    // 토큰이 로그·오류 메시지에 찍히지 않게 가립니다.
    override fun toString(): String = "OpsApiProperties(url=$url, internalToken=***)"
}

/** 앱 로그 조회입니다. Loki 자격 증명을 가진 운영 관리에 묻습니다(ADR 0036). */
interface AppLogClient {
    /**
     * 그 환경 이미지의 로그를 가져온다.
     *
     * @throws BusinessException 설정이 없거나 운영 관리에 Loki가 없을 때 (503, ERR-LOG-03), 그 밖의 실패 (502, ERR-COMMON-07)
     */
    fun fetch(
        projectId: Long,
        env: RouteEnv,
        range: AppLogRange,
        level: AppLogLevelFilter,
        limit: Int,
    ): OpsAppLogs
}

/**
 * 운영 관리 앱 로그 내부 API(`GET /internal/v1/apps/{projectId}/logs`, INT-06) 구현입니다. 내부 호출 JWT를 Bearer로 붙입니다.
 * [restClientBuilder]는 테스트에서 MockRestServiceServer에 연결한 builder를 넣을 때만 지정합니다.
 */
@Component
class OpsAppLogClient(
    private val properties: OpsApiProperties,
    restClientBuilder: RestClient.Builder = RestClient.builder().requestFactory(timeouts()),
) : AppLogClient {
    private val log = LoggerFactory.getLogger(javaClass)

    private val restClient: RestClient =
        restClientBuilder
            .baseUrl(properties.url.trimEnd('/'))
            .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer ${properties.internalToken}")
            .build()

    override fun fetch(
        projectId: Long,
        env: RouteEnv,
        range: AppLogRange,
        level: AppLogLevelFilter,
        limit: Int,
    ): OpsAppLogs {
        if (!properties.isConfigured) {
            log.warn("운영 관리 내부 호출 설정(OPS_BASE_URL, DEPLOYMENT_OPS_INTERNAL_TOKEN)이 없어 앱 로그를 조회하지 않습니다.")
            throw BusinessException(ErrorCode.LOG_STORE_NOT_READY)
        }
        return try {
            restClient
                .get()
                .uri(
                    "/internal/v1/apps/{projectId}/logs?env={env}&range={range}&level={level}&limit={limit}",
                    projectId,
                    env,
                    range.param,
                    level,
                    limit,
                ).exchange { _, response ->
                    val status = response.statusCode.value()
                    when {
                        response.statusCode.is2xxSuccessful -> response.bodyTo(Envelope::class.java)?.data
                        status == SERVICE_UNAVAILABLE -> throw BusinessException(ErrorCode.LOG_STORE_NOT_READY)
                        else -> {
                            log.error("운영 관리 앱 로그 조회 실패: projectId={} env={} HTTP {}", projectId, env, status)
                            null
                        }
                    }
                } ?: throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        } catch (e: RestClientException) {
            log.error("운영 관리 앱 로그 호출 실패: projectId={} env={}", projectId, env, e)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class Envelope(
        val data: OpsAppLogs,
    )

    private companion object {
        const val SERVICE_UNAVAILABLE = 503

        // 운영 관리가 Loki를 두 번(건수, 로그) 10초까지 기다리므로 읽기 제한을 넉넉히 둡니다.
        fun timeouts() =
            SimpleClientHttpRequestFactory().apply {
                setConnectTimeout(Duration.ofSeconds(2))
                setReadTimeout(Duration.ofSeconds(25))
            }
    }
}
