package kr.co.gscode.management.metrics

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 통합 테스트용 가짜 Prometheus(`/api/v1/query_range`)입니다. 처음 쓸 때 로컬 HTTP 서버를 띄우고, 모든 통합 테스트가 같은 서버를 씁니다.
 * [respond]로 질의마다 돌려줄 응답(상태 코드, 본문)을 정하고, [requests]로 받은 요청의 쿼리 파라미터를 확인합니다.
 */
object FakePrometheus {
    val requests = CopyOnWriteArrayList<Map<String, String>>()

    @Volatile
    var respond: (Map<String, String>) -> Pair<Int, String> = { 200 to matrix(emptyList()) }

    private val server: HttpServer by lazy {
        HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
            createContext("/api/v1/query_range") { exchange ->
                val params =
                    exchange.requestURI.rawQuery.split("&").associate {
                        val (key, value) = it.split("=", limit = 2)
                        key to URLDecoder.decode(value, Charsets.UTF_8)
                    }
                requests += params
                val (status, body) = respond(params)
                val bytes = body.toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(status, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            start()
        }
    }

    val url: String get() = "http://localhost:${server.address.port}"

    fun reset() {
        requests.clear()
        respond = { 200 to matrix(emptyList()) }
    }

    /** 라벨 없는 시계열 하나를 담은 범위 질의 응답입니다. 값이 없으면 빈 결과입니다. */
    fun matrix(values: List<Pair<Long, String>>): String =
        if (values.isEmpty()) podMatrix(emptyMap()) else response(listOf(series("{}", values)))

    /** pod마다 시계열 하나(`sum by (pod)` 결과)를 담은 범위 질의 응답입니다. 키는 pod 이름입니다. */
    fun podMatrix(series: Map<String, List<Pair<Long, String>>>): String =
        response(series.map { (pod, values) -> series("""{"pod":"$pod"}""", values) })

    private fun series(
        metric: String,
        values: List<Pair<Long, String>>,
    ) = """{"metric":$metric,"values":[${values.joinToString(",") { (at, value) -> """[$at,"$value"]""" }}]}"""

    private fun response(series: List<String>) =
        """{"status":"success","data":{"resultType":"matrix","result":[${series.joinToString(",")}]}}"""
}
