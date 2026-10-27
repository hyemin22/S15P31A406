package kr.co.gscode.management.metrics.client

import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.util.UriBuilder
import tools.jackson.databind.JsonNode
import java.net.URI
import java.net.http.HttpClient
import java.time.Duration
import java.time.Instant

/**
 * Prometheus HTTP API의 범위 질의(`/api/v1/query_range`)로 지표 시계열을 가져옵니다(기능 명세서 9.1.6).
 * 주소(`PROMETHEUS_URL`)를 비우면 부르지 않고 데이터 없음으로 답합니다(로컬).
 */
@Component
class PrometheusClient(
    properties: PrometheusProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val restClient: RestClient? =
        properties.url.takeIf { it.isNotBlank() }?.let { url ->
            RestClient
                .builder()
                .baseUrl(url)
                .requestFactory(
                    JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()).apply {
                        setReadTimeout(READ_TIMEOUT)
                    },
                ).defaultHeaders { if (properties.username.isNotBlank()) it.setBasicAuth(properties.username, properties.password) }
                .build()
        }

    /**
     * 범위 질의를 한다.
     *
     * @return 결과 시계열. 시계열마다 라벨과 시각별 값이 있고, 값이 없거나 NaN·무한대인 시각은 빠집니다.
     * @throws BusinessException 요청이 실패했거나 Prometheus가 오류로 답했을 때 (502, ERR-COMMON-07)
     */
    fun queryRange(
        query: String,
        start: Instant,
        end: Instant,
        step: Duration,
    ): List<PrometheusSeries> {
        val client = restClient ?: return emptyList()
        val result =
            request(client, query) {
                it
                    .path("/api/v1/query_range")
                    .queryParam("query", "{query}")
                    .queryParam("start", start.epochSecond)
                    .queryParam("end", end.epochSecond)
                    .queryParam("step", step.seconds)
                    .build(query)
            }
        return result.map { series ->
            PrometheusSeries(
                labels = labelsOf(series),
                values =
                    series
                        .path("values")
                        .mapNotNull { point ->
                            point[1].asString().toDoubleOrNull()?.takeIf { it.isFinite() }?.let { value ->
                                Instant.ofEpochMilli((point[0].asDouble() * 1000).toLong()) to value
                            }
                        }.toMap(),
            )
        }
    }

    /**
     * 지금 시각의 값을 묻는다(`/api/v1/query`). 앱 목록처럼 시계열 없이 현재 값 하나만 필요할 때 씁니다.
     *
     * @return 결과 표본. 값이 NaN·무한대인 표본은 빠집니다.
     * @throws BusinessException 요청이 실패했거나 Prometheus가 오류로 답했을 때 (502, ERR-COMMON-07)
     */
    fun query(query: String): List<PrometheusSample> {
        val client = restClient ?: return emptyList()
        val result = request(client, query) { it.path("/api/v1/query").queryParam("query", "{query}").build(query) }
        return result.mapNotNull { sample ->
            sample.path("value")[1]?.asString()?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { value ->
                PrometheusSample(labelsOf(sample), value)
            }
        }
    }

    // 성공 응답의 data.result를 돌려줍니다. JsonNode의 map은 Jackson 멤버 함수라, 목록으로 바꿔 Kotlin 함수를 쓰게 합니다.
    private fun request(
        client: RestClient,
        query: String,
        uri: (UriBuilder) -> URI,
    ): List<JsonNode> {
        val body =
            try {
                client
                    .get()
                    .uri { builder -> uri(builder) }
                    .retrieve()
                    .body(JsonNode::class.java)
            } catch (e: RestClientException) {
                log.warn("Prometheus 조회가 실패했습니다. query={}, reason={}", query, e.message)
                throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_FAILED)
            }
        if (body?.path("status")?.asString() != "success") {
            log.warn("Prometheus가 오류로 답했습니다. query={}, error={}", query, body?.path("error")?.asString())
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_FAILED)
        }
        return body.path("data").path("result").toList()
    }

    private fun labelsOf(series: JsonNode): Map<String, String> =
        series.path("metric").properties().associate { (name, value) -> name to value.asString() }

    private companion object {
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(5)
        val READ_TIMEOUT: Duration = Duration.ofSeconds(10)
    }
}
