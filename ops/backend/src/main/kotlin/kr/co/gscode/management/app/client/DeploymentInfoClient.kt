package kr.co.gscode.management.app.client

import kr.co.gscode.management.health.domain.AppEnv
import org.slf4j.LoggerFactory
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import tools.jackson.databind.JsonNode
import java.net.http.HttpClient
import java.time.Duration
import java.time.OffsetDateTime

/**
 * 배포 플랫폼 내부 API에서 앱의 마지막 배포 시각과 리소스 상한을 가져옵니다(기능 명세서 9.1.3·9.1.6, S15P31A406-206).
 *
 * - 여러 앱을 한 번에 묻습니다(`GET /internal/v1/projects/deploy-info?projectIds=`). 앱 목록은 한 페이지 앱을 한 번에, 앱 상세는 하나만 넣어 부릅니다.
 * - 운영 관리 내부 호출 토큰(`OPS_DEPLOYMENT_INTERNAL_TOKEN`)을 `Authorization: Bearer`로 붙입니다.
 * - 주소나 토큰을 비우면 부르지 않습니다(로컬). 부르지 않았거나 실패하면 빈 결과를 주고, 쓰는 쪽은 그 값만 null로 두고 정상 응답합니다.
 * - 앱 상세는 읽기 트랜잭션 안에서 부르므로 타임아웃을 짧게 둡니다.
 */
@Component
class DeploymentInfoClient(
    properties: DeploymentInfoProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val restClient: RestClient? =
        if (properties.url.isBlank() || properties.internalToken.isBlank()) {
            null
        } else {
            RestClient
                .builder()
                .baseUrl(properties.url)
                .requestFactory(
                    JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()).apply {
                        setReadTimeout(READ_TIMEOUT)
                    },
                ).defaultHeaders { it.setBearerAuth(properties.internalToken) }
                .build()
        }

    /**
     * 앱들의 배포 정보를 조회한다.
     *
     * @param projectIds 앱 ID. 한 번에 최대 [MAX_PROJECTS]개
     * @return 앱 ID별 배포 정보. 배포 플랫폼에 없는 앱은 빠지고, 부르지 않았거나 실패하면 비어 있습니다.
     */
    fun find(projectIds: Collection<Long>): Map<Long, DeploymentInfo> {
        val client = restClient ?: return emptyMap()
        if (projectIds.isEmpty()) return emptyMap()
        require(projectIds.size <= MAX_PROJECTS) { "배포 정보는 한 번에 ${MAX_PROJECTS}개까지 묻습니다." }
        val body =
            try {
                client
                    .get()
                    .uri { it.path(PATH).queryParam("projectIds", projectIds.joinToString(",")).build() }
                    .retrieve()
                    .body(JsonNode::class.java)
            } catch (e: RestClientException) {
                log.warn("배포 정보 조회가 실패했습니다. projectIds={}, reason={}", projectIds, e.message)
                return emptyMap()
            }
        val items = body?.path("data")
        if (items == null || !items.isArray) {
            log.warn("배포 정보 응답에 data 목록이 없습니다. projectIds={}", projectIds)
            return emptyMap()
        }
        // JsonNode의 map은 Jackson 멤버 함수라, 목록으로 바꾼 뒤 Kotlin 함수를 씁니다.
        return items
            .toList()
            .mapNotNull { item ->
                item
                    .path("projectId")
                    .takeIf { it.isIntegralNumber }
                    ?.longValue()
                    ?.let { it to deploymentInfo(item) }
            }.toMap()
    }

    // 값 하나가 이상하면 그 값만 빼고 나머지는 씁니다.
    private fun deploymentInfo(item: JsonNode): DeploymentInfo =
        DeploymentInfo(
            lastDeployedAt =
                item
                    .path("environments")
                    .toList()
                    .mapNotNull { environment ->
                        val env =
                            AppEnv.entries.firstOrNull {
                                it.name ==
                                    environment.path("env").takeIf { node -> node.isString }?.stringValue()
                            }
                        val deployedAt =
                            environment
                                .path("lastDeployedAt")
                                .takeIf { it.isString }
                                ?.let { runCatching { OffsetDateTime.parse(it.stringValue()) }.getOrNull() }
                        if (env == null || deployedAt == null) null else env to deployedAt
                    }.toMap(),
            limits =
                item.path("limits").let { limits ->
                    val cpu = limits.path("cpuMillicores")
                    val memory = limits.path("memoryMiB")
                    if (cpu.canConvertToInt() && cpu.isIntegralNumber && memory.canConvertToInt() && memory.isIntegralNumber) {
                        ResourceLimits(cpu.intValue(), memory.intValue())
                    } else {
                        null
                    }
                },
        )

    companion object {
        /** 한 번에 물을 수 있는 앱 수입니다. 앱 목록 한 페이지의 최대 크기와 같습니다. */
        const val MAX_PROJECTS = 100

        private const val PATH = "/internal/v1/projects/deploy-info"
        private val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(1)
        private val READ_TIMEOUT: Duration = Duration.ofSeconds(2)
    }
}
