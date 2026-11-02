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
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.OffsetDateTime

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
    private val jsonMapper = JsonMapper.builder().build()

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

    /**
     * 리소스 트리에서 Job([jobName])의 pod 중 가장 늦게 만든 것을 찾고, 그 pod의 manifest에서 컨테이너 상태를 읽습니다.
     * 훅 Job도 Application의 리소스 트리에 있습니다. 실패해도 진행 판단은 Application 상태로 하므로 예외를 던지지 않고 null입니다.
     */
    override fun findJobContainer(
        application: String,
        jobName: String,
        container: String,
    ): JobContainerState? {
        if (!isEnabled) return null
        return try {
            val tree = getJson("/applications/{name}/resource-tree", application) ?: return null
            val pod =
                tree
                    .path("nodes")
                    .filter { node ->
                        node.path("kind").asString() == "Pod" &&
                            node.path("parentRefs").any { it.path("kind").asString() == "Job" && it.path("name").asString() == jobName }
                    }.maxByOrNull { it.path("createdAt").asString("") } ?: return null
            val namespace = pod.path("namespace").asString()
            val podName = pod.path("name").asString()
            val resource =
                getJson(
                    "/applications/{name}/resource?namespace={namespace}&resourceName={pod}&version=v1&kind=Pod&group=",
                    application,
                    namespace,
                    podName,
                ) ?: return null
            val manifest = jsonMapper.readTree(resource.path("manifest").asString("{}"))
            val statuses =
                manifest.path("status").path("initContainerStatuses").toList() + manifest.path("status").path("containerStatuses").toList()
            val status = statuses.firstOrNull { it.path("name").asString() == container } ?: return null
            val terminated = status.path("state").path("terminated")
            val running = status.path("state").path("running")
            JobContainerState(
                namespace,
                podName,
                (
                    terminated.path("startedAt").takeIf {
                        it.isString
                    } ?: running.path("startedAt").takeIf { it.isString }
                )?.asString()?.let(OffsetDateTime::parse),
                terminated
                    .path("finishedAt")
                    .takeIf { it.isString }
                    ?.asString()
                    ?.let(OffsetDateTime::parse),
                terminated.path("exitCode").takeIf { it.isNumber }?.asInt(),
            )
        } catch (e: RuntimeException) {
            log.warn("Argo CD에서 Job 상태를 읽지 못했습니다. application={} job={}", application, jobName, e)
            null
        }
    }

    /**
     * 리소스 트리의 Pod 노드 중 Job이 만들지 않은 것에서 Argo CD가 적어 둔 대기 사유(`info`의 `Status Reason`)를 읽습니다.
     * 실패해도 기동 판단은 헬스체크로 하므로 예외를 던지지 않고 빈 목록입니다.
     */
    override fun findPodProblems(application: String): List<PodProblem> {
        if (!isEnabled) return emptyList()
        return try {
            val tree = getJson("/applications/{name}/resource-tree", application) ?: return emptyList()
            tree
                .path("nodes")
                .filter { node ->
                    node.path("kind").asString() == "Pod" &&
                        node.path("parentRefs").none { it.path("kind").asString() == "Job" }
                }.mapNotNull { node ->
                    val reason =
                        node
                            .path("info")
                            .firstOrNull { it.path("name").asString() == "Status Reason" }
                            ?.path("value")
                            ?.asString()
                    if (reason in PodProblem.FATAL_REASONS) PodProblem(node.path("name").asString(), checkNotNull(reason)) else null
                }
        } catch (e: RuntimeException) {
            log.warn("Argo CD에서 pod 상태를 읽지 못했습니다. application={}", application, e)
            emptyList()
        }
    }

    /** 로그 API는 한 줄에 JSON 하나(`{"result": {"content": …}}`)씩 돌려줍니다. */
    override fun readLogs(
        application: String,
        namespace: String,
        podName: String,
        container: String,
        tailLines: Int,
    ): String? {
        if (!isEnabled) return null
        return try {
            val body =
                restClient
                    .get()
                    .uri(
                        "/applications/{name}/logs?namespace={namespace}&podName={pod}&container={container}&tailLines={tail}&follow=false",
                        application,
                        namespace,
                        podName,
                        container,
                        tailLines,
                    ).exchange { _, response ->
                        if (response.statusCode.is2xxSuccessful) {
                            response.bodyTo(String::class.java)
                        } else {
                            log.warn("Argo CD 로그 조회 실패: {} HTTP {}", application, response.statusCode.value())
                            null
                        }
                    } ?: return null
            body
                .lineSequence()
                .filter { it.isNotBlank() }
                .mapNotNull { line ->
                    jsonMapper
                        .readTree(line)
                        .path("result")
                        .path("content")
                        .takeIf { it.isString }
                        ?.asString()
                }.joinToString("\n")
        } catch (e: RuntimeException) {
            log.warn("Argo CD 로그를 읽지 못했습니다. application={} pod={}", application, podName, e)
            null
        }
    }

    private fun getJson(
        uri: String,
        vararg variables: Any,
    ): JsonNode? =
        restClient
            .get()
            .uri(uri, *variables)
            .exchange { _, response ->
                if (response.statusCode.is2xxSuccessful) {
                    response.bodyTo(String::class.java)?.let(jsonMapper::readTree)
                } else {
                    log.warn("Argo CD 조회 실패: {} HTTP {}", uri, response.statusCode.value())
                    null
                }
            }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class ApplicationBody(
        val status: Status? = null,
    ) {
        fun toApplication() =
            ArgoApplication(
                status?.sync?.status,
                status?.sync?.revision,
                status?.health?.status,
                status?.operationState?.phase,
                status?.operationState?.syncResult?.revision,
                status?.operationState?.startedAt?.let(OffsetDateTime::parse),
                status?.operationState?.message,
            )

        @JsonIgnoreProperties(ignoreUnknown = true)
        data class Status(
            val sync: Sync? = null,
            val health: Health? = null,
            val operationState: OperationState? = null,
        )

        @JsonIgnoreProperties(ignoreUnknown = true)
        data class OperationState(
            val phase: String? = null,
            val syncResult: SyncResult? = null,
            val startedAt: String? = null,
            val message: String? = null,
        )

        @JsonIgnoreProperties(ignoreUnknown = true)
        data class SyncResult(
            val revision: String? = null,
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
