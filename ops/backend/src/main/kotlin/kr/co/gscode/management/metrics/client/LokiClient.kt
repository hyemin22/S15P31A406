package kr.co.gscode.management.metrics.client

import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.http.timeoutRequestFactory
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import tools.jackson.databind.JsonNode
import java.time.Duration
import java.time.Instant

/**
 * Loki HTTP API의 로그 범위 질의(`/loki/api/v1/query_range`)로 최근 로그를 가져옵니다(기능 명세서 9.1.7).
 * 앱 로그 조회(INT-06)는 순간 질의(`/loki/api/v1/query`)로 라벨별 건수도 셉니다. 오류(OPS-04)는 같은 범위 질의로 점 간격마다 오류 로그 건수도 셉니다.
 * 주소(`LOKI_URL`)를 비우면 부르지 않고 로그 없음으로 답합니다(로컬).
 */
@Component
class LokiClient(
    properties: LokiProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val restClient: RestClient? =
        properties.url.takeIf { it.isNotBlank() }?.let { url ->
            RestClient
                .builder()
                .baseUrl(url)
                .requestFactory(
                    timeoutRequestFactory(CONNECT_TIMEOUT, READ_TIMEOUT),
                ).defaultHeaders { if (properties.username.isNotBlank()) it.setBasicAuth(properties.username, properties.password) }
                .build()
        }

    /** 주소를 설정해 실제로 조회하는지입니다. false면 [queryLogs]·[countBy]·[countRange]가 빈 결과를 줍니다. */
    val isConfigured: Boolean get() = restClient != null

    /**
     * 기간 안의 로그를 최신순으로 가져온다.
     *
     * @param query LogQL 로그 질의
     * @param limit 가져올 최대 줄 수. 여러 스트림을 합쳐 최신순으로 자릅니다.
     * @return 최신순 로그
     * @throws BusinessException 요청이 실패했거나 Loki가 오류로 답했을 때 (502, ERR-COMMON-07)
     */
    fun queryLogs(
        query: String,
        start: Instant,
        end: Instant,
        limit: Int,
    ): List<LokiLogLine> {
        val client = restClient ?: return emptyList()
        val body =
            try {
                client
                    .get()
                    .uri {
                        it
                            .path("/loki/api/v1/query_range")
                            .queryParam("query", "{query}")
                            .queryParam("start", toNanos(start))
                            .queryParam("end", toNanos(end))
                            .queryParam("limit", limit)
                            .queryParam("direction", "backward")
                            .build(query)
                    }.retrieve()
                    .body(JsonNode::class.java)
            } catch (e: RestClientException) {
                log.warn("Loki 조회가 실패했습니다. query={}, reason={}", query, e.message)
                throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_FAILED)
            }
        if (body?.path("status")?.asString() != "success") {
            log.warn("Loki가 오류로 답했습니다. query={}, status={}", query, body?.path("status")?.asString())
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_FAILED)
        }
        // JsonNode의 map은 Jackson 멤버 함수라, 목록으로 바꾼 뒤 Kotlin map을 씁니다.
        return body
            .path("data")
            .path("result")
            .toList()
            .flatMap { stream ->
                val labels = stream.path("stream").properties().associate { (name, value) -> name to value.asString() }
                stream.path("values").toList().map { entry -> LokiLogLine(labels, fromNanos(entry[0].asString()), entry[1].asString()) }
            }.sortedByDescending { it.at }
            .take(limit)
    }

    /**
     * LogQL 지표 질의(`sum by (<라벨>) (count_over_time(...))`)를 [at] 시각에 한 번 계산해 라벨 값별 건수를 돌려준다.
     *
     * @param query `sum by (label)`로 묶은 LogQL 지표 질의
     * @param label 묶은 라벨 이름
     * @return 라벨 값별 건수. 로그가 없는 값은 빠집니다.
     * @throws BusinessException 요청이 실패했거나 Loki가 오류로 답했을 때 (502, ERR-COMMON-07)
     */
    fun countBy(
        query: String,
        label: String,
        at: Instant,
    ): Map<String, Long> {
        val client = restClient ?: return emptyMap()
        val body =
            try {
                client
                    .get()
                    .uri {
                        it
                            .path("/loki/api/v1/query")
                            .queryParam("query", "{query}")
                            .queryParam("time", toNanos(at))
                            .build(query)
                    }.retrieve()
                    .body(JsonNode::class.java)
            } catch (e: RestClientException) {
                log.warn("Loki 건수 조회가 실패했습니다. query={}, reason={}", query, e.message)
                throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_FAILED)
            }
        if (body?.path("status")?.asString() != "success") {
            log.warn("Loki가 오류로 답했습니다. query={}, status={}", query, body?.path("status")?.asString())
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_FAILED)
        }
        return body
            .path("data")
            .path("result")
            .toList()
            .associate { sample ->
                sample.path("metric").path(label).asString() to
                    sample
                        .path("value")[1]
                        .asString()
                        .toDouble()
                        .toLong()
            }
    }

    /**
     * LogQL 지표 질의(`sum(count_over_time(...))`)를 [start]부터 [end]까지 [step]마다 계산해 시각별 건수를 돌려준다(OPS-04 오류 로그 건수).
     *
     * @param query 시계열 하나로 묶은 LogQL 지표 질의
     * @return 시각별 건수. 로그가 없는 시각은 빠집니다.
     * @throws BusinessException 요청이 실패했거나 Loki가 오류로 답했을 때 (502, ERR-COMMON-07)
     */
    fun countRange(
        query: String,
        start: Instant,
        end: Instant,
        step: Duration,
    ): Map<Instant, Long> {
        val client = restClient ?: return emptyMap()
        val body =
            try {
                client
                    .get()
                    .uri {
                        it
                            .path("/loki/api/v1/query_range")
                            .queryParam("query", "{query}")
                            .queryParam("start", toNanos(start))
                            .queryParam("end", toNanos(end))
                            .queryParam("step", step.seconds)
                            .build(query)
                    }.retrieve()
                    .body(JsonNode::class.java)
            } catch (e: RestClientException) {
                log.warn("Loki 건수 조회가 실패했습니다. query={}, reason={}", query, e.message)
                throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_FAILED)
            }
        if (body?.path("status")?.asString() != "success") {
            log.warn("Loki가 오류로 답했습니다. query={}, status={}", query, body?.path("status")?.asString())
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_FAILED)
        }
        // 지표 질의 결과(matrix)의 점은 [초, "값"]입니다.
        return body
            .path("data")
            .path("result")
            .toList()
            .flatMap { series ->
                series.path("values").toList().map { point ->
                    Instant.ofEpochMilli((point[0].asDouble() * 1000).toLong()) to point[1].asString().toDouble().toLong()
                }
            }.groupBy({ it.first }, { it.second })
            .mapValues { (_, counts) -> counts.sum() }
    }

    private fun toNanos(at: Instant): String = "${at.epochSecond}${"%09d".format(at.nano)}"

    private fun fromNanos(value: String): Instant {
        val nanos = value.toBigInteger()
        val (seconds, rest) = nanos.divideAndRemainder(NANOS_PER_SECOND)
        return Instant.ofEpochSecond(seconds.toLong(), rest.toLong())
    }

    private companion object {
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(5)
        val READ_TIMEOUT: Duration = Duration.ofSeconds(10)
        val NANOS_PER_SECOND = 1_000_000_000.toBigInteger()
    }
}
