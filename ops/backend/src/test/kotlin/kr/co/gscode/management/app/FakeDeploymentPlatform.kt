package kr.co.gscode.management.app

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 통합 테스트용 가짜 배포 플랫폼 내부 API(배포 정보 `/internal/v1/projects/deploy-info`, 담당 변경 `/internal/v1/projects/{id}/owner`,
 * 런타임 제어 `/internal/v1/projects/{id}/execution`·`resources`·`publish-requests/cancel`)입니다.
 * 처음 쓸 때 로컬 HTTP 서버를 띄우고, 모든 통합 테스트가 같은 서버를 씁니다.
 * [respond]·[respondOwner]·[respondRuntime]으로 돌려줄 응답(상태 코드, 본문)을 정하고, [requests]·[ownerChanges]·[runtimeCalls]로 받은 요청을 확인합니다.
 * 기본 응답은 배포 정보가 아무 앱도 모르는 빈 목록, 담당 변경과 런타임 제어가 204입니다.
 */
object FakeDeploymentPlatform {
    /** 운영 관리에 넣는 내부 호출 토큰입니다. */
    const val TOKEN = "test-ops-deployment-internal-token"

    val requests = CopyOnWriteArrayList<Request>()

    @Volatile
    var respond: (Request) -> Pair<Int, String> = { 200 to deployInfo() }

    val ownerChanges = CopyOnWriteArrayList<OwnerChange>()

    @Volatile
    var respondOwner: (OwnerChange) -> Int = { 204 }

    val runtimeCalls = CopyOnWriteArrayList<OwnerChange>()

    @Volatile
    var respondRuntime: (OwnerChange) -> Int = { 204 }

    /**
     * 런타임 조회(재시작 전 점검·기동 실패 감지)의 200 응답 본문입니다. null이면 [respondRuntime]의 상태만 답합니다.
     * 기본은 띄울 수 없는 환경도, 기동 실패도 없다는 응답입니다.
     */
    @Volatile
    var respondRuntimeBody: (OwnerChange) -> String? = ::noRuntimeProblem

    /** [respondRuntimeBody]가 본문을 줄 때의 상태 코드입니다. 기본은 200이고, 거절(409) 본문을 줄 때 바꿉니다. */
    @Volatile
    var respondRuntimeBodyStatus: (OwnerChange) -> Int = { 200 }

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
            createContext("/internal/v1/projects/") { exchange ->
                val path = exchange.requestURI.path
                val body = exchange.requestBody.use { String(it.readAllBytes()) }
                val authorization = exchange.requestHeaders.getFirst("Authorization")
                val runtime = RUNTIME_PATH.matchEntire(path)
                var responseBody: String? = null
                val status =
                    if (runtime != null) {
                        // 조회(GET)는 본문 대신 쿼리 문자열을 남깁니다.
                        val call =
                            OwnerChange(
                                exchange.requestMethod,
                                runtime.groupValues[1].toLong(),
                                if (exchange.requestMethod == "GET") exchange.requestURI.rawQuery.orEmpty() else body,
                                authorization,
                                runtime.groupValues[2],
                            )
                        runtimeCalls += call
                        responseBody = respondRuntimeBody(call)
                        if (responseBody != null) respondRuntimeBodyStatus(call) else respondRuntime(call)
                    } else {
                        val projectId =
                            OWNER_PATH
                                .matchEntire(path)
                                ?.groupValues
                                ?.get(1)
                                ?.toLong()
                        val change = OwnerChange(exchange.requestMethod, projectId, body, authorization)
                        ownerChanges += change
                        if (projectId == null) 404 else respondOwner(change)
                    }
                val bytes = responseBody?.toByteArray()
                if (bytes == null) {
                    exchange.sendResponseHeaders(status, -1)
                    exchange.close()
                } else {
                    exchange.responseHeaders.add("Content-Type", "application/json")
                    exchange.sendResponseHeaders(status, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }
            }
            start()
        }
    }

    val url: String get() = "http://localhost:${server.address.port}"

    fun reset() {
        requests.clear()
        respond = { 200 to deployInfo() }
        ownerChanges.clear()
        respondOwner = { 204 }
        runtimeCalls.clear()
        respondRuntime = { 204 }
        respondRuntimeBody = ::noRuntimeProblem
        respondRuntimeBodyStatus = { 200 }
    }

    private fun noRuntimeProblem(call: OwnerChange): String? =
        when (call.action) {
            "restart-check" -> """{"data":[]}"""
            "startup-failure" -> """{"data":{"reason":null}}"""
            "dev-release/revert" -> """{"data":{"revertedFrom":"${call.projectId}-r2","revertedTo":"${call.projectId}-r1"}}"""
            else -> null
        }

    private val OWNER_PATH = Regex("^/internal/v1/projects/(\\d+)/owner$")
    private val RUNTIME_PATH =
        Regex(
            "^/internal/v1/projects/(\\d+)/(execution|resources|publish-requests/cancel|restart-check|startup-failure|dev-release/revert|stop-precheck|quiesce|database/delete|database/restore|purge)$",
        )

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

    /**
     * 받은 담당 변경·런타임 제어 요청입니다.
     *
     * @property method HTTP 메서드
     * @property projectId 경로의 앱 ID. 경로가 다르면 null
     * @property body 요청 본문(JSON). 조회(GET)면 쿼리 문자열
     * @property authorization `Authorization` 헤더
     * @property action 런타임 제어의 경로 끝(`execution`·`resources`·`publish-requests/cancel`·`restart-check`·`startup-failure`). 담당 변경이면 null
     */
    data class OwnerChange(
        val method: String,
        val projectId: Long?,
        val body: String,
        val authorization: String?,
        val action: String? = null,
    )
}
