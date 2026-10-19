package kr.co.gscode.deployment.jenkins

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import java.net.URI
import java.util.UUID

/**
 * Jenkins Remote Access API 구현입니다. API 토큰으로 Basic 인증하므로 CSRF crumb가 필요 없습니다.
 * [restClientBuilder]는 테스트에서 MockRestServiceServer에 연결한 builder를 넣을 때만 지정합니다.
 */
@Component
class RestJenkinsClient(
    private val properties: JenkinsProperties,
    restClientBuilder: RestClient.Builder = RestClient.builder(),
) : JenkinsClient {
    private val log = LoggerFactory.getLogger(javaClass)

    private val restClient: RestClient =
        restClientBuilder
            .baseUrl(properties.baseUrl.trimEnd('/'))
            .defaultHeaders { it.setBasicAuth(properties.username, properties.apiToken) }
            .build()

    /** 파라미터 이름은 Jenkins Job 정의(infra/jenkins/jobs/gscode_pipeline.groovy)와 맞춥니다. */
    override fun triggerPipeline(request: PipelineTriggerRequest): QueuedPipeline =
        call {
            val requestId = UUID.randomUUID().toString()
            val parameters =
                LinkedMultiValueMap<String, String>().apply {
                    add("REQUEST_ID", requestId)
                    add("PROJECT_ID", request.projectId.toString())
                    add("REPO_URL", request.repoUrl)
                    add("GIT_REF", request.gitRef)
                }
            restClient
                .post()
                .uri("/job/{job}/buildWithParameters", properties.pipelineJob)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(parameters)
                .exchange { _, response ->
                    if (!response.statusCode.is2xxSuccessful) {
                        log.error("Jenkins 파이프라인 실행 실패: HTTP {}", response.statusCode.value())
                        throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
                    }
                    QueuedPipeline(requestId, response.headers.location?.let(::queueItemId))
                }
        }

    /** 설정이 없거나 네트워크 오류가 나면 ERR-COMMON-07로 바꿉니다. */
    private fun <T> call(block: () -> T): T {
        if (!properties.isConfigured) {
            log.error("Jenkins 연동 설정(JENKINS_BASE_URL, JENKINS_USERNAME, JENKINS_API_TOKEN)이 없습니다.")
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
        return try {
            block()
        } catch (e: RestClientException) {
            log.error("Jenkins 호출 실패", e)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
    }

    /** Jenkins는 대기열 주소(`.../queue/item/{id}/`)를 Location 헤더로 줍니다. */
    private fun queueItemId(location: URI): Long? =
        QUEUE_ITEM_PATH
            .find(location.path.orEmpty())
            ?.groupValues
            ?.get(1)
            ?.toLongOrNull()

    private companion object {
        val QUEUE_ITEM_PATH = Regex("/queue/item/(\\d+)/?$")
    }
}
