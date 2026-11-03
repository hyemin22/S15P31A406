package kr.co.gscode.deployment.project.service

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import kr.co.gscode.deployment.applog.OpsApiProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import java.time.Duration
import java.time.OffsetDateTime

/** 운영 관리에 담당자의 운영 중지를 맡깁니다(INT-14, S15P31A406-240). 중지 절차(백업·DB 삭제·주소 닫기)는 운영 관리가 진행합니다. */
interface OpsStopClient {
    /**
     * 중지를 시작하고 시작 기록을 돌려줍니다.
     *
     * @throws BusinessException 앱이 없을 때 (404, ERR-PROJ-01), 운영 중이 아니거나 운영 관리 작업이 진행 중일 때 (409, ERR-SVC-01),
     * 설정이 없거나 그 밖의 실패 (502, ERR-COMMON-07)
     */
    fun stop(
        projectId: Long,
        actorId: Long,
        reason: String,
    ): OpsStopStarted
}

/** 운영 관리가 남긴 중지 시작 기록입니다. */
@JsonIgnoreProperties(ignoreUnknown = true)
data class OpsStopStarted(
    val eventId: Long,
    val startedAt: OffsetDateTime,
)

/**
 * 운영 관리 내부 API(`POST /internal/v1/apps/{projectId}/stop`, INT-14) 구현입니다. 앱 로그(INT-06)와 같은 내부 호출 JWT를 Bearer로 붙입니다.
 * [restClientBuilder]는 테스트에서 MockRestServiceServer에 연결한 builder를 넣을 때만 지정합니다.
 */
@Component
class HttpOpsStopClient(
    private val properties: OpsApiProperties,
    restClientBuilder: RestClient.Builder = RestClient.builder().requestFactory(timeouts()),
) : OpsStopClient {
    private val log = LoggerFactory.getLogger(javaClass)

    private val restClient: RestClient =
        restClientBuilder
            .baseUrl(properties.url.trimEnd('/'))
            .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer ${properties.internalToken}")
            .build()

    override fun stop(
        projectId: Long,
        actorId: Long,
        reason: String,
    ): OpsStopStarted {
        if (!properties.isConfigured) {
            log.warn("운영 관리 내부 호출 설정(OPS_BASE_URL, DEPLOYMENT_OPS_INTERNAL_TOKEN)이 없어 운영 중지를 맡기지 못했습니다. projectId={}", projectId)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
        return try {
            restClient
                .post()
                .uri("/internal/v1/apps/{projectId}/stop", projectId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(mapOf("actorId" to actorId, "reason" to reason))
                .exchange { _, response ->
                    when (response.statusCode.value()) {
                        HttpStatus.ACCEPTED.value() -> response.bodyTo(Envelope::class.java)?.data
                        HttpStatus.NOT_FOUND.value() -> throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
                        HttpStatus.CONFLICT.value() -> throw BusinessException(ErrorCode.APP_IN_CLEANUP)
                        else -> {
                            log.error("운영 관리 운영 중지 실패: projectId={} HTTP {}", projectId, response.statusCode.value())
                            null
                        }
                    }
                } ?: throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        } catch (e: RestClientException) {
            log.error("운영 관리 운영 중지 호출 실패: projectId={}", projectId, e)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class Envelope(
        val data: OpsStopStarted,
    )

    private companion object {
        fun timeouts() =
            SimpleClientHttpRequestFactory().apply {
                setConnectTimeout(Duration.ofSeconds(2))
                setReadTimeout(Duration.ofSeconds(10))
            }
    }
}
