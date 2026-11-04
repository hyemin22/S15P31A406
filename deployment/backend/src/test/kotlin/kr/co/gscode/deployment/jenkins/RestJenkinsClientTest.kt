package kr.co.gscode.deployment.jenkins

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.project.domain.AppType
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.mock.http.client.MockClientHttpRequest
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.RequestMatcher
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.response.MockRestResponseCreators.withException
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URI
import java.time.OffsetDateTime
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RestJenkinsClientTest {
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val client = RestJenkinsClient(JenkinsProperties(BASE_URL, USERNAME, API_TOKEN, DISPATCH_JOB, APP_FOLDER), builder)

    @Test
    fun `최종 삭제는 앱 폴더의 해당 Job만 지우고 이미 없으면 성공한다`() {
        server
            .expect(
                RequestMatcher {
                    assertEquals("/queue/api/json", it.uri.path)
                },
            ).andRespond(withSuccess("""{"items":[]}""", MediaType.APPLICATION_JSON))
        server
            .expect(
                RequestMatcher {
                    assertEquals("/job/$DISPATCH_JOB/api/json", it.uri.path)
                },
            ).andRespond(withSuccess("""{"allBuilds":[]}""", MediaType.APPLICATION_JSON))
        server.expect(RequestMatcher { assertEquals("$APP_JOB_PATH/api/json", it.uri.path) }).andRespond(withStatus(HttpStatus.NOT_FOUND))
        server
            .expect(
                org.springframework.test.web.client.match.MockRestRequestMatchers
                    .requestTo("$BASE_URL$APP_JOB_PATH/doDelete"),
            ).andExpect(method(HttpMethod.POST))
            .andExpect(header(HttpHeaders.AUTHORIZATION, BASIC_AUTH))
            .andRespond(withStatus(HttpStatus.NOT_FOUND))
        client.deleteAppJob(APP_JOB)
        server.verify()
        assertFailsWith<IllegalArgumentException> { client.deleteAppJob("../gscode-dispatch") }
    }

    @Test
    fun `실행 중인 앱 빌드는 멈추고 종료 반영 전에는 Job을 삭제하지 않는다`() {
        server
            .expect(
                RequestMatcher {
                    assertEquals("/queue/api/json", it.uri.path)
                },
            ).andRespond(withSuccess("""{"items":[]}""", MediaType.APPLICATION_JSON))
        server
            .expect(
                RequestMatcher {
                    assertEquals("/job/$DISPATCH_JOB/api/json", it.uri.path)
                },
            ).andRespond(withSuccess("""{"allBuilds":[]}""", MediaType.APPLICATION_JSON))
        server
            .expect(
                RequestMatcher {
                    assertEquals("$APP_JOB_PATH/api/json", it.uri.path)
                },
            ).andRespond(withSuccess("""{"allBuilds":[{"number":1,"inProgress":true}]}""", MediaType.APPLICATION_JSON))
        server
            .expect(
                RequestMatcher {
                    assertEquals("$APP_JOB_PATH/1/stop", it.uri.path)
                },
            ).andExpect(method(HttpMethod.POST))
            .andRespond(withStatus(HttpStatus.FOUND))
        assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) { client.deleteAppJob(APP_JOB) }
        server.verify()
    }

    @Test
    fun `앱 중단은 입구 대기열과 앱 Job 대기열을 모두 취소하고 다른 앱 대기열은 그대로 둔다`() {
        server
            .expect(path("/queue/api/json"))
            .andRespond(
                json(
                    """{"items": [
                      {"id": 1, "task": {"url": "$BASE_URL/job/$DISPATCH_JOB/"},
                       "actions": [{"parameters": [{"name": "APP_JOB", "value": "$APP_JOB"}]}]},
                      {"id": 2, "task": {"url": "$BASE_URL$APP_JOB_PATH/"}, "actions": ${parameters(REQUEST_ID)}},
                      {"id": 3, "task": {"url": "$BASE_URL/job/$APP_FOLDER/job/$APP_JOB-0/"}, "actions": ${parameters(REQUEST_ID)}},
                      {"id": 4, "task": {"url": "$BASE_URL/job/$DISPATCH_JOB/"},
                       "actions": [{"parameters": [{"name": "APP_JOB", "value": "other-4"}]}]}
                    ]}""",
                ),
            )
        for (id in listOf(1, 2)) {
            server
                .expect(path("/queue/cancelItem"))
                .andExpect(method(HttpMethod.POST))
                .andExpect { assertEquals("id=$id", it.uri.query) }
                .andRespond(withStatus(HttpStatus.NOT_FOUND))
        }
        server.expect(path("/job/$DISPATCH_JOB/api/json")).andRespond(json(builds("allBuilds")))
        server.expect(path("$APP_JOB_PATH/api/json")).andRespond(json(builds("allBuilds")))

        client.stopAppPipelines(APP_JOB)
        server.verify()
    }

    private val request =
        PipelineTriggerRequest(
            APP_JOB,
            REQUEST_ID,
            3,
            7,
            "https://gitlab.example.com/gscode-apps/oil-stock.git",
            "main",
            AppType.FE_BE,
        )

    @Test
    fun `API 토큰으로 인증해 입구 Job을 앱 Job 이름과 파라미터로 실행하고 대기열 번호를 돌려준다`() {
        server
            .expect(path("/job/$DISPATCH_JOB/buildWithParameters"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header(HttpHeaders.AUTHORIZATION, BASIC_AUTH))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
            .andExpect(
                content().formDataContains(
                    mapOf(
                        "APP_JOB" to APP_JOB,
                        "REQUEST_ID" to REQUEST_ID,
                        "PROJECT_ID" to "3",
                        "REQUESTER_ID" to "7",
                        "REPO_URL" to "https://gitlab.example.com/gscode-apps/oil-stock.git",
                        "GIT_REF" to "main",
                        "APP_TYPE" to "FE_BE",
                    ),
                ),
            ).andExpect { request ->
                // 개발 규칙과 Jenkins 검사는 별개라 규칙 버전을 넘기지 않습니다(ADR 0040).
                val body = (request as MockClientHttpRequest).bodyAsString
                assertFalse("POLICY_REF" in body || "CHECK_REF" in body, body)
            }.andRespond(withStatus(HttpStatus.CREATED).location(URI.create("$BASE_URL/queue/item/42/")))

        assertEquals(QueuedPipeline(REQUEST_ID, 42), client.triggerPipeline(request))
        server.verify()
    }

    @Test
    fun `썸네일 촬영 Job을 프로젝트·배포 ID·확인용 주소·촬영 토큰 파라미터로 실행한다`() {
        server
            .expect(path("/job/gscode-thumbnail/buildWithParameters"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header(HttpHeaders.AUTHORIZATION, BASIC_AUTH))
            .andExpect(
                content().formDataContains(
                    mapOf(
                        "PROJECT_ID" to "3",
                        "REQUEST_ID" to REQUEST_ID,
                        "TARGET_URL" to "https://oil-stock.dev.gscode.co.kr/",
                        "CAPTURE_TOKEN" to "a.b.c",
                    ),
                ),
            ).andRespond(withStatus(HttpStatus.CREATED))

        client.triggerThumbnailCapture(
            "gscode-thumbnail",
            ThumbnailCaptureTrigger(3, REQUEST_ID, "https://oil-stock.dev.gscode.co.kr/", "a.b.c"),
        )
        server.verify()
    }

    @Test
    fun `보안 검사 Job을 공개 요청·검사 ID·산출물·커밋 파라미터로 실행하고 실패 응답은 ERR-COMMON-07이다`() {
        val trigger =
            SecurityScanTrigger(
                publishRequestId = 12,
                projectId = 3,
                scanId = "0123456789abcdef0123456789abcdef",
                imageName = "registry/oil-stock@sha256:abc",
                appKind = "static",
                repoUrl = "https://gitlab.example.com/gscode-apps/oil-stock.git",
                gitRef = "head000",
            )
        server
            .expect(path("/job/gscode-security-scan/buildWithParameters"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header(HttpHeaders.AUTHORIZATION, BASIC_AUTH))
            .andExpect(
                content().formDataContains(
                    mapOf(
                        "PUBLISH_REQUEST_ID" to "12",
                        "PROJECT_ID" to "3",
                        "SCAN_ID" to "0123456789abcdef0123456789abcdef",
                        "IMAGE_NAME" to "registry/oil-stock@sha256:abc",
                        "APP_KIND" to "static",
                        "REPO_URL" to "https://gitlab.example.com/gscode-apps/oil-stock.git",
                        "GIT_REF" to "head000",
                    ),
                ),
            ).andRespond(withStatus(HttpStatus.CREATED))
        server.expect(path("/job/gscode-security-scan/buildWithParameters")).andRespond(withStatus(HttpStatus.NOT_FOUND))

        client.triggerSecurityScan("gscode-security-scan", trigger)
        val error = assertFailsWith<BusinessException> { client.triggerSecurityScan("gscode-security-scan", trigger) }
        assertEquals(ErrorCode.EXTERNAL_SYSTEM_ERROR, error.errorCode)
        server.verify()
    }

    @Test
    fun `대기열 주소가 없어도 배포 ID는 돌려준다`() {
        server.expect(path("/job/$DISPATCH_JOB/buildWithParameters")).andRespond(withStatus(HttpStatus.CREATED))

        assertNull(client.triggerPipeline(request).queueItemId)
    }

    @Test
    fun `대기열에 있으면 QUEUED다`() {
        server.expect(path("/queue/api/json")).andRespond(json(queue(REQUEST_ID)))

        assertEquals(PipelineRun(PipelineStatus.QUEUED), client.findRun(APP_JOB, REQUEST_ID))
        server.verify()
    }

    @Test
    fun `진행 중인 앱 빌드는 IN_PROGRESS이고 첨부 파일을 읽지 않는다`() {
        server.expect(path("/queue/api/json")).andRespond(json(queue("3-other")))
        server.expect(path("$APP_JOB_PATH/api/json")).andRespond(json(builds("allBuilds", build(12, null, inProgress = true))))

        val run = checkNotNull(client.findRun(APP_JOB, REQUEST_ID))

        assertEquals(PipelineStatus.IN_PROGRESS, run.status)
        assertEquals(12, run.buildNumber)
        assertEquals("main", run.gitRef)
        assertTrue(OffsetDateTime.parse("2026-10-20T10:00:00+09:00").isEqual(run.startedAt))
        assertNull(run.durationMs)
        assertNull(run.report)
        server.verify()
    }

    @Test
    fun `끝난 앱 빌드는 결과와 첨부 파일의 단계별 결과를 돌려준다`() {
        server.expect(path("/queue/api/json")).andRespond(json(queue()))
        server
            .expect(path("$APP_JOB_PATH/api/json"))
            .andRespond(json(builds("allBuilds", build(13, "SUCCESS", requestId = "3-newer"), build(12, "FAILURE"))))
        server.expect(path("$APP_JOB_PATH/12/artifact/pipeline-result.json")).andRespond(
            json(
                """
                {
                  "requestId": "$REQUEST_ID", "result": "FAILURE", "commitSha": "abc1234", "imageName": null,
                  "stages": [
                    {"name": "Verify", "status": "SUCCESS", "durationMs": 1000},
                    {"name": "Build", "status": "FAILURE", "durationMs": 2000},
                    {"name": "Test", "status": "NOT_RUN", "durationMs": null}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val run = checkNotNull(client.findRun(APP_JOB, REQUEST_ID))

        assertEquals(PipelineStatus.FAILED, run.status)
        assertEquals(12, run.buildNumber)
        assertEquals(9590, run.durationMs)
        assertEquals(
            PipelineReport(
                commitSha = "abc1234",
                stages =
                    listOf(
                        StageReport("Verify", StageStatus.SUCCESS, 1000),
                        StageReport("Build", StageStatus.FAILURE, 2000),
                        StageReport("Test", StageStatus.NOT_RUN, null),
                    ),
            ),
            run.report,
        )
        server.verify()
    }

    @Test
    fun `첨부 파일의 Lint·Security Scan 단계와 경고를 읽는다`() {
        server.expect(path("/queue/api/json")).andRespond(json(queue()))
        server.expect(path("$APP_JOB_PATH/api/json")).andRespond(json(builds("allBuilds", build(12, "SUCCESS"))))
        server.expect(path("$APP_JOB_PATH/12/artifact/pipeline-result.json")).andRespond(
            json(
                """
                {
                  "requestId": "$REQUEST_ID", "result": "SUCCESS", "commitSha": "abc1234", "imageName": "r/apps/a@sha256:1",
                  "stages": [
                    {"name": "Lint", "status": "SUCCESS", "durationMs": 1000},
                    {"name": "Security Scan", "status": "SUCCESS", "durationMs": 2000}
                  ],
                  "failures": [],
                  "warnings": [
                    {"ruleId": "G-08", "title": "ESLint 경고: unused (no-unused-vars)", "location": {"path": "frontend/src/a.ts", "line": 2},
                     "detail": "ESLint 경고: unused (no-unused-vars)", "fixRequest": null, "secretExposed": false}
                  ],
                  "warningCount": 7
                }
                """.trimIndent(),
            ),
        )

        val report = checkNotNull(client.findRun(APP_JOB, REQUEST_ID)?.report)

        assertEquals(listOf("Lint", "Security Scan"), report.stages.map { it.name })
        assertEquals(
            listOf(
                PipelineFailure(
                    "G-08",
                    "ESLint 경고: unused (no-unused-vars)",
                    FailureLocation("frontend/src/a.ts", 2),
                    "ESLint 경고: unused (no-unused-vars)",
                ),
            ),
            report.warnings,
        )
        assertEquals(7, report.warningCount)
        server.verify()
    }

    @Test
    fun `Jenkins 빌드 결과를 배포 상태로 바꾸고, 첨부 파일이 없으면 단계별 결과를 비워 둔다`() {
        val expected =
            mapOf(
                "SUCCESS" to PipelineStatus.SUCCEEDED,
                "UNSTABLE" to PipelineStatus.FAILED,
                "ABORTED" to PipelineStatus.CANCELED,
            )
        expected.keys.forEach { result ->
            server.expect(path("/queue/api/json")).andRespond(json(queue()))
            server.expect(path("$APP_JOB_PATH/api/json")).andRespond(json(builds("allBuilds", build(12, result))))
            server.expect(path("$APP_JOB_PATH/12/artifact/pipeline-result.json")).andRespond(withStatus(HttpStatus.NOT_FOUND))
        }

        expected.forEach { (result, status) ->
            val run = checkNotNull(client.findRun(APP_JOB, REQUEST_ID))

            assertEquals(status, run.status, result)
            assertNull(run.report)
        }
        server.verify()
    }

    @Test
    fun `앱 Job이 아직 없으면 입구 Job에서 찾고, 실행 중이면 QUEUED이고 실패했으면 FAILED다`() {
        val expected = listOf(build(5, null, inProgress = true) to PipelineStatus.QUEUED, build(5, "FAILURE") to PipelineStatus.FAILED)
        expected.forEach { (dispatchBuild, _) ->
            server.expect(path("/queue/api/json")).andRespond(json(queue()))
            server.expect(path("$APP_JOB_PATH/api/json")).andRespond(withStatus(HttpStatus.NOT_FOUND))
            server.expect(path("/job/$DISPATCH_JOB/api/json")).andRespond(json(builds("builds", dispatchBuild)))
        }

        expected.forEach { (_, status) ->
            val run = checkNotNull(client.findRun(APP_JOB, REQUEST_ID))

            assertEquals(status, run.status)
            assertNull(run.buildNumber)
        }
        server.verify()
    }

    @Test
    fun `어디에도 없으면 null이다`() {
        server.expect(path("/queue/api/json")).andRespond(json(queue()))
        server.expect(path("$APP_JOB_PATH/api/json")).andRespond(json(builds("allBuilds", build(12, "SUCCESS", requestId = "3-other"))))
        server.expect(path("/job/$DISPATCH_JOB/api/json")).andRespond(json(builds("builds")))

        assertNull(client.findRun(APP_JOB, REQUEST_ID))
        server.verify()
    }

    @Test
    fun `Jenkins 오류나 네트워크 오류는 ERR-COMMON-07이다`() {
        server.expect(path("/job/$DISPATCH_JOB/buildWithParameters")).andRespond(withStatus(HttpStatus.NOT_FOUND))
        server.expect(path("/job/$DISPATCH_JOB/buildWithParameters")).andRespond(withStatus(HttpStatus.UNAUTHORIZED))
        server.expect(path("/job/$DISPATCH_JOB/buildWithParameters")).andRespond(withException(IOException("연결 실패")))
        server.expect(path("/queue/api/json")).andRespond(withStatus(HttpStatus.FORBIDDEN))
        server.expect(path("/queue/api/json")).andRespond(json(queue()))
        server.expect(path("$APP_JOB_PATH/api/json")).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR))

        repeat(3) { assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) { client.triggerPipeline(request) } }
        repeat(2) { assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) { client.findRun(APP_JOB, REQUEST_ID) } }
        server.verify()
    }

    @Test
    fun `설정이 없으면 호출하지 않고 ERR-COMMON-07이다`() {
        val unconfigured = RestJenkinsClient(JenkinsProperties())

        assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) { unconfigured.triggerPipeline(request) }
        assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) { unconfigured.findRun(APP_JOB, REQUEST_ID) }
    }

    @Test
    fun `빌드 로그는 앱 Job 빌드의 consoleText를 읽고, 길면 뒷부분만 줄 단위로 남긴다`() {
        server.expect(path("$APP_JOB_PATH/api/json")).andRespond(json(builds("allBuilds", build(12, "FAILURE"))))
        server
            .expect(path("$APP_JOB_PATH/12/consoleText"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess("첫 줄입니다\n둘째 줄\nERROR: 빌드 실패\n", MediaType.TEXT_PLAIN))

        val log = checkNotNull(client.readLog(APP_JOB, REQUEST_ID, maxBytes = 30))

        assertEquals(BuildLog(12, "ERROR: 빌드 실패\n", truncated = true), log)
        server.verify()
    }

    @Test
    fun `앱 Job 빌드가 없으면 입구 Job 빌드의 로그를 읽고, 어디에도 없으면 null이다`() {
        server.expect(path("$APP_JOB_PATH/api/json")).andRespond(withStatus(HttpStatus.NOT_FOUND))
        server.expect(path("/job/$DISPATCH_JOB/api/json")).andRespond(json(builds("builds", build(5, "FAILURE"))))
        server.expect(path("/job/$DISPATCH_JOB/5/consoleText")).andRespond(withSuccess("앱 Job을 만들지 못했습니다\n", MediaType.TEXT_PLAIN))
        server.expect(path("$APP_JOB_PATH/api/json")).andRespond(json(builds("allBuilds")))
        server.expect(path("/job/$DISPATCH_JOB/api/json")).andRespond(json(builds("builds")))

        assertEquals(BuildLog(null, "앱 Job을 만들지 못했습니다\n", truncated = false), client.readLog(APP_JOB, REQUEST_ID, 1024))
        assertNull(client.readLog(APP_JOB, REQUEST_ID, 1024))
        server.verify()
    }

    @Test
    fun `취소는 실행 중인 입구 Job 빌드, 대기열 항목, 앱 Job 빌드를 멈춘다`() {
        server.expect(path("/job/$DISPATCH_JOB/api/json")).andRespond(json(builds("builds", build(5, null, inProgress = true))))
        // Jenkins는 멈춘 뒤 빌드 페이지로 302를 줍니다.
        server
            .expect(path("/job/$DISPATCH_JOB/5/stop"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withStatus(HttpStatus.FOUND).location(URI.create("$BASE_URL/job/$DISPATCH_JOB/5/")))
        server.expect(path("/queue/api/json")).andRespond(json(queue("3-other", REQUEST_ID)))
        server
            .expect(path("/queue/cancelItem"))
            .andExpect(method(HttpMethod.POST))
            .andExpect { assertEquals("id=2", it.uri.query) }
            // 일부 Jenkins는 취소한 뒤 없는 주소로 보내 404가 옵니다.
            .andRespond(withStatus(HttpStatus.NOT_FOUND))
        server.expect(path("$APP_JOB_PATH/api/json")).andRespond(json(builds("allBuilds", build(12, null, inProgress = true))))
        server.expect(path("$APP_JOB_PATH/12/stop")).andExpect(method(HttpMethod.POST)).andRespond(withStatus(HttpStatus.OK))

        assertTrue(client.cancelRun(APP_JOB, REQUEST_ID))
        server.verify()
    }

    @Test
    fun `이미 끝난 실행은 멈추지 않고 false이며, 멈출 권한이 없으면 ERR-COMMON-07이다`() {
        server.expect(path("/job/$DISPATCH_JOB/api/json")).andRespond(json(builds("builds", build(5, "SUCCESS"))))
        server.expect(path("/queue/api/json")).andRespond(json(queue()))
        server.expect(path("$APP_JOB_PATH/api/json")).andRespond(json(builds("allBuilds", build(12, "FAILURE"))))
        server.expect(path("/job/$DISPATCH_JOB/api/json")).andRespond(json(builds("builds")))
        server.expect(path("/queue/api/json")).andRespond(json(queue(REQUEST_ID)))
        server.expect(path("/queue/cancelItem")).andRespond(withStatus(HttpStatus.FORBIDDEN))

        assertFalse(client.cancelRun(APP_JOB, REQUEST_ID))
        assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) { client.cancelRun(APP_JOB, REQUEST_ID) }
        server.verify()
    }

    @Test
    fun `취소는 Jenkins가 주는 302를 따라가지 않고 성공으로 본다`() {
        // 빌드·대기열 페이지는 POST를 받지 않으므로, 따라가면 403이 됩니다.
        val requests = CopyOnWriteArrayList<String>()
        val jenkins =
            HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/") { exchange ->
                    exchange.use {
                        val path = it.requestURI.path
                        requests += "${it.requestMethod} $path"
                        when {
                            path == "/job/$DISPATCH_JOB/api/json" -> it.respondJson(builds("builds", build(5, null, inProgress = true)))
                            path == "/queue/api/json" -> it.respondJson(queue(REQUEST_ID))
                            path == "$APP_JOB_PATH/api/json" -> it.respondJson(builds("allBuilds", build(12, null, inProgress = true)))
                            path.endsWith("/stop") -> it.redirect(path.removeSuffix("stop"))
                            path == "/queue/cancelItem" -> it.redirect("/queue/")
                            else -> it.sendResponseHeaders(HttpStatus.FORBIDDEN.value(), -1)
                        }
                    }
                }
                start()
            }
        try {
            val baseUrl = "http://127.0.0.1:${jenkins.address.port}"
            val realClient = RestJenkinsClient(JenkinsProperties(baseUrl, USERNAME, API_TOKEN, DISPATCH_JOB, APP_FOLDER))

            assertTrue(realClient.cancelRun(APP_JOB, REQUEST_ID))
            assertEquals(
                listOf(
                    "GET /job/$DISPATCH_JOB/api/json",
                    "POST /job/$DISPATCH_JOB/5/stop",
                    "GET /queue/api/json",
                    "POST /queue/cancelItem",
                    "GET $APP_JOB_PATH/api/json",
                    "POST $APP_JOB_PATH/12/stop",
                ),
                requests,
            )
        } finally {
            jenkins.stop(0)
        }
    }

    @Test
    fun `로그 뒷부분 읽기는 여러 번에 나눠 받아도 마지막 바이트만 남기고, 짧으면 자르지 않는다`() {
        val long = (1..200).joinToString("") { "line-$it\n" }

        val (tail, truncated) = LogTail.read(long.byteInputStream(), 25)

        assertTrue(truncated)
        assertEquals("line-199\nline-200\n", tail)
        assertEquals("짧은 로그" to false, LogTail.read("짧은 로그".byteInputStream(), 1024))
        assertEquals("" to false, LogTail.read(ByteArray(0).inputStream(), 8))
    }

    /** 쿼리(tree)는 빼고 경로만 비교합니다. */
    private fun path(expected: String) = RequestMatcher { assertEquals(expected, it.uri.path) }

    private fun json(body: String) = withSuccess(body, MediaType.APPLICATION_JSON)

    /** Jenkins는 빌드 파라미터를 actions 중 ParametersAction에 담고, 다른 action은 빈 객체로 줍니다. */
    private fun parameters(requestId: String) =
        """[{}, {"_class": "hudson.model.ParametersAction", "parameters": [
             {"name": "REQUEST_ID", "value": "$requestId"}, {"name": "GIT_REF", "value": "main"}, {"name": "DRY_RUN", "value": false}
           ]}]"""

    private fun queue(vararg requestIds: String) =
        """{"items": [${requestIds.mapIndexed { i, id -> """{"id": ${i + 1}, "actions": ${parameters(id)}}""" }.joinToString()}]}"""

    private fun builds(
        field: String,
        vararg builds: String,
    ) = """{"_class": "org.jenkinsci.plugins.workflow.job.WorkflowJob", "$field": [${builds.joinToString()}]}"""

    private fun build(
        number: Int,
        result: String?,
        inProgress: Boolean = false,
        requestId: String = REQUEST_ID,
    ) = """
        {"number": $number, "result": ${result?.let { "\"$it\"" }}, "inProgress": $inProgress,
         "timestamp": 1792458000000, "duration": ${if (inProgress) 0 else 9590}, "actions": ${parameters(requestId)}}
        """

    private fun HttpExchange.respondJson(body: String) {
        val bytes = body.toByteArray()
        responseHeaders.add(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
        sendResponseHeaders(HttpStatus.OK.value(), bytes.size.toLong())
        responseBody.write(bytes)
    }

    private fun HttpExchange.redirect(location: String) {
        responseHeaders.add(HttpHeaders.LOCATION, location)
        sendResponseHeaders(HttpStatus.FOUND.value(), -1)
    }

    private fun assertErrorCode(
        expected: ErrorCode,
        block: () -> Unit,
    ) {
        assertEquals(expected, assertFailsWith<BusinessException> { block() }.errorCode)
    }

    private companion object {
        const val BASE_URL = "https://jenkins.example.com"
        const val USERNAME = "gscode-platform"
        const val API_TOKEN = "test-api-token"
        const val DISPATCH_JOB = "gscode-dispatch"
        const val APP_FOLDER = "apps"
        const val APP_JOB = "oil-stock-3"
        const val APP_JOB_PATH = "/job/$APP_FOLDER/job/$APP_JOB"
        const val REQUEST_ID = "3-5f0c2a7e4b1d4a8e9a570d7f3c2b9e11"
        val BASIC_AUTH = "Basic " + Base64.getEncoder().encodeToString("$USERNAME:$API_TOKEN".toByteArray())
    }
}
