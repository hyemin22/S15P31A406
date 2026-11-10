package kr.co.gscode.management.metrics

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 통합 테스트용 가짜 Loki(`/loki/api/v1/query_range`, 건수는 `/loki/api/v1/query`)입니다. 처음 쓸 때 로컬 HTTP 서버를 띄우고, 모든 통합 테스트가 같은 서버를 씁니다.
 * [respond]로 돌려줄 응답(상태 코드, 본문)을 정하고, [requests]로 받은 요청의 쿼리 파라미터를 확인합니다.
 * 순간 질의는 [respondCounts]로 응답을 정하고 [countRequests]로 확인합니다.
 * 범위 질의 중 지표 질의(`sum(`으로 시작)는 [respondRangeCounts]로 응답을 정하고 [rangeCountRequests]로 확인합니다.
 */
object FakeLoki {
    val requests = CopyOnWriteArrayList<Map<String, String>>()

    val countRequests = CopyOnWriteArrayList<Map<String, String>>()

    val rangeCountRequests = CopyOnWriteArrayList<Map<String, String>>()

    @Volatile
    var respond: (Map<String, String>) -> Pair<Int, String> = { 200 to streams(emptyMap()) }

    @Volatile
    var respondCounts: (Map<String, String>) -> Pair<Int, String> = { 200 to counts(emptyMap()) }

    @Volatile
    var respondRangeCounts: (Map<String, String>) -> Pair<Int, String> = { 200 to rangeCounts(emptyMap()) }

    private val server: HttpServer by lazy {
        HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
            createContext("/loki/api/v1/query_range") { exchange ->
                val params = params(exchange)
                if (params.getValue("query").startsWith("sum(")) {
                    reply(exchange, params, rangeCountRequests, respondRangeCounts)
                } else {
                    reply(exchange, params, requests, respond)
                }
            }
            createContext("/loki/api/v1/query") { exchange -> reply(exchange, params(exchange), countRequests, respondCounts) }
            start()
        }
    }

    val url: String get() = "http://localhost:${server.address.port}"

    fun reset() {
        requests.clear()
        countRequests.clear()
        rangeCountRequests.clear()
        respond = { 200 to streams(emptyMap()) }
        respondCounts = { 200 to counts(emptyMap()) }
        respondRangeCounts = { 200 to rangeCounts(emptyMap()) }
    }

    private fun params(exchange: HttpExchange): Map<String, String> =
        exchange.requestURI.rawQuery.split("&").associate {
            val (key, value) = it.split("=", limit = 2)
            key to URLDecoder.decode(value, Charsets.UTF_8)
        }

    private fun reply(
        exchange: HttpExchange,
        params: Map<String, String>,
        received: MutableList<Map<String, String>>,
        responder: (Map<String, String>) -> Pair<Int, String>,
    ) {
        received += params
        val (status, body) = responder(params)
        val bytes = body.toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    /** `level` 라벨 값별 건수를 담은 순간 질의(vector) 응답입니다. */
    fun counts(counts: Map<String, Long>): String {
        val result = counts.map { (level, count) -> """{"metric":{"level":"$level"},"value":[1700000000,"$count"]}""" }
        return """{"status":"success","data":{"resultType":"vector","result":[${result.joinToString(",")}]}}"""
    }

    /** 시계열 하나(`sum(count_over_time(...))` 결과)를 담은 범위 지표 질의(matrix) 응답입니다. 키는 초 단위 시각입니다. 비면 빈 결과입니다. */
    fun rangeCounts(counts: Map<Long, Long>): String {
        val result =
            if (counts.isEmpty()) {
                ""
            } else {
                """{"metric":{},"values":[${counts.entries.joinToString(",") { (at, count) -> """[$at,"$count"]""" }}]}"""
            }
        return """{"status":"success","data":{"resultType":"matrix","result":[$result]}}"""
    }

    /** 라벨(`source`, `level`)을 직접 정한 스트림 하나의 로그 질의 응답입니다. */
    fun stream(
        labels: Map<String, String>,
        lines: List<Pair<Instant, String>>,
    ): String {
        val values = lines.joinToString(",") { (at, line) -> """["${at.epochSecond}${"%09d".format(at.nano)}","${jsonString(line)}"]""" }
        val stream = labels.entries.joinToString(",") { (name, value) -> "\"$name\":\"$value\"" }
        return """{"status":"success","data":{"resultType":"streams","result":[{"stream":{$stream},"values":[$values]}]}}"""
    }

    /** `source` 라벨마다 스트림 하나를 담은 로그 질의 응답입니다. 키는 `source` 값이고, 값은 (시각, 로그 줄) 목록입니다. */
    fun streams(streams: Map<String, List<Pair<Instant, String>>>): String {
        val result =
            streams.map { (source, lines) ->
                val values =
                    lines.joinToString(",") { (at, line) -> """["${at.epochSecond}${"%09d".format(at.nano)}","${jsonString(line)}"]""" }
                """{"stream":{"source":"$source","level":"error"},"values":[$values]}"""
            }
        return """{"status":"success","data":{"resultType":"streams","result":[${result.joinToString(",")}]}}"""
    }

    // 로그 줄을 JSON 문자열 값으로 씁니다. 앱이 JSON으로 남긴 줄도 원문 그대로 담깁니다.
    private fun jsonString(value: String) =
        value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\t", "\\t")
}
