package kr.co.gscode.management.metrics

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 통합 테스트용 가짜 Loki(`/loki/api/v1/query_range`)입니다. 처음 쓸 때 로컬 HTTP 서버를 띄우고, 모든 통합 테스트가 같은 서버를 씁니다.
 * [respond]로 돌려줄 응답(상태 코드, 본문)을 정하고, [requests]로 받은 요청의 쿼리 파라미터를 확인합니다.
 */
object FakeLoki {
    val requests = CopyOnWriteArrayList<Map<String, String>>()

    @Volatile
    var respond: (Map<String, String>) -> Pair<Int, String> = { 200 to streams(emptyMap()) }

    private val server: HttpServer by lazy {
        HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
            createContext("/loki/api/v1/query_range") { exchange ->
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
        respond = { 200 to streams(emptyMap()) }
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
