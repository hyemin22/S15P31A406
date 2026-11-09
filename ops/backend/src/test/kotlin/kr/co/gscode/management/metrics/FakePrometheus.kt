package kr.co.gscode.management.metrics

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 통합 테스트용 가짜 Prometheus(범위 질의 `/api/v1/query_range`, 현재 값 질의 `/api/v1/query`)입니다.
 * 처음 쓸 때 로컬 HTTP 서버를 띄우고, 모든 통합 테스트가 같은 서버를 씁니다.
 * [respond]·[respondInstant]로 질의마다 돌려줄 응답(상태 코드, 본문)을 정하고, [requests]·[instantRequests]로 받은 요청의 쿼리 파라미터를 확인합니다.
 */
object FakePrometheus {
    val requests = CopyOnWriteArrayList<Map<String, String>>()
    val instantRequests = CopyOnWriteArrayList<Map<String, String>>()

    @Volatile
    var respond: (Map<String, String>) -> Pair<Int, String> = { 200 to matrix(emptyList()) }

    @Volatile
    var respondInstant: (Map<String, String>) -> Pair<Int, String> = { 200 to vector(emptyList()) }

    private val server: HttpServer by lazy {
        HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
            createContext("/api/v1/query_range") { exchange -> handle(exchange, requests, respond) }
            createContext("/api/v1/query") { exchange -> handle(exchange, instantRequests, respondInstant) }
            start()
        }
    }

    val url: String get() = "http://localhost:${server.address.port}"

    fun reset() {
        requests.clear()
        instantRequests.clear()
        respond = { 200 to matrix(emptyList()) }
        respondInstant = { 200 to vector(emptyList()) }
    }

    /** 현재 값 질의 응답입니다. 표본마다 라벨과 값입니다. */
    fun vector(samples: List<Pair<Map<String, String>, String>>): String {
        val result =
            samples.joinToString(",") { (labels, value) ->
                val metric = labels.entries.joinToString(",", "{", "}") { (key, label) -> """"$key":"$label"""" }
                """{"metric":$metric,"value":[1761548400,"$value"]}"""
            }
        return """{"status":"success","data":{"resultType":"vector","result":[$result]}}"""
    }

    private fun handle(
        exchange: HttpExchange,
        received: MutableList<Map<String, String>>,
        reply: (Map<String, String>) -> Pair<Int, String>,
    ) {
        val params =
            exchange.requestURI.rawQuery.split("&").associate {
                val (key, value) = it.split("=", limit = 2)
                key to URLDecoder.decode(value, Charsets.UTF_8)
            }
        received += params
        val (status, body) = reply(params)
        val bytes = body.toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    /** 라벨 없는 시계열 하나를 담은 범위 질의 응답입니다. 값이 없으면 빈 결과입니다. */
    fun matrix(values: List<Pair<Long, String>>): String =
        if (values.isEmpty()) podMatrix(emptyMap()) else response(listOf(series("{}", values)))

    /** pod마다 시계열 하나(`sum by (pod)` 결과)를 담은 범위 질의 응답입니다. 키는 pod 이름입니다. */
    fun podMatrix(series: Map<String, List<Pair<Long, String>>>): String =
        response(series.map { (pod, values) -> series("""{"pod":"$pod"}""", values) })

    /** 요청 지표처럼 `status`·`uri` 라벨이 붙은 시계열들의 범위 질의 응답입니다. 키는 (상태 코드, 주소)입니다. */
    fun statusMatrix(series: Map<Pair<String, String>, List<Pair<Long, String>>>): String =
        response(series.map { (key, values) -> series("""{"status":"${key.first}","uri":"${key.second}"}""", values) })

    private fun series(
        metric: String,
        values: List<Pair<Long, String>>,
    ) = """{"metric":$metric,"values":[${values.joinToString(",") { (at, value) -> """[$at,"$value"]""" }}]}"""

    private fun response(series: List<String>) =
        """{"status":"success","data":{"resultType":"matrix","result":[${series.joinToString(",")}]}}"""
}
