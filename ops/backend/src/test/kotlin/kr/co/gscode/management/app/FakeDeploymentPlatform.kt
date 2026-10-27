package kr.co.gscode.management.app

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 통합 테스트용 가짜 배포 플랫폼 내부 API(`/internal/v1/projects/deploy-info`)입니다. 처음 쓸 때 로컬 HTTP 서버를 띄우고, 모든 통합 테스트가 같은 서버를 씁니다.
 * [respond]로 돌려줄 응답(상태 코드, 본문)을 정하고, [requests]로 받은 요청을 확인합니다. 기본 응답은 아무 앱도 모르는 빈 목록입니다.
 */
object FakeDeploymentPlatform {
    /** 운영 관리에 넣는 내부 호출 토큰입니다. */
    const val TOKEN = "test-ops-deployment-internal-token"

    val requests = CopyOnWriteArrayList<Request>()

    @Volatile
    var respond: (Request) -> Pair<Int, String> = { 200 to deployInfo() }

    private val server: HttpServer by lazy {
        HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
            createContext("/internal/v1/projects/deploy-info") { exchange ->
                val projectIds =
                    exchange.requestURI.rawQuery
                        ?.split("&")
                        ?.firstOrNull { it.startsWith("projectIds=") }
                        ?.let { URLDecoder.decode(it.substringAfter("="), Charsets.UTF_8) }
                val request = Request(projectIds, exchange.requestHeaders.getFirst("Authorization"))
                requests += request
                val (status, body) = respond(request)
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
        respond = { 200 to deployInfo() }
    }

    /** 앱들의 배포 정보 응답입니다. 항목은 [project]로 만듭니다. */
    fun deployInfo(vararg projects: String): String = """{"data":[${projects.joinToString(",")}]}"""

    /** 앱 하나의 배포 정보입니다. [lastDeployedAt]은 환경 이름 → 시각(ISO 8601)이고, [limits]는 (millicore, MiB)입니다. */
    fun project(
        projectId: Long,
        lastDeployedAt: Map<String, String> = emptyMap(),
        limits: Pair<Int, Int>? = null,
    ): String {
        val environments = lastDeployedAt.entries.joinToString(",") { (env, at) -> """{"env":"$env","lastDeployedAt":"$at"}""" }
        val limitsJson = limits?.let { (cpu, memory) -> """{"cpuMillicores":$cpu,"memoryMiB":$memory}""" } ?: "null"
        return """{"projectId":$projectId,"environments":[$environments],"limits":$limitsJson}"""
    }

    /**
     * 받은 요청입니다.
     *
     * @property projectIds 쿼리의 `projectIds`(쉼표로 이은 앱 ID)
     * @property authorization `Authorization` 헤더
     */
    data class Request(
        val projectIds: String?,
        val authorization: String?,
    )
}
