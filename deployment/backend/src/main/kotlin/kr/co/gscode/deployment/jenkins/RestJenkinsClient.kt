package kr.co.gscode.deployment.jenkins

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Jenkins Remote Access API 구현입니다. API 토큰으로 Basic 인증하므로 CSRF crumb가 필요 없습니다.
 * 플랫폼 계정은 읽기와 실행 권한만 있습니다. 앱 Job은 입구 Job이 만듭니다(infra/jenkins/pipelines/dispatch.Jenkinsfile).
 * 리다이렉트는 따라가지 않습니다([noRedirectRequestFactory]).
 * [restClientBuilder]는 테스트에서 MockRestServiceServer에 연결한 builder를 넣을 때만 지정합니다.
 */
@Component
class RestJenkinsClient(
    private val properties: JenkinsProperties,
    restClientBuilder: RestClient.Builder = RestClient.builder().requestFactory(noRedirectRequestFactory()),
) : JenkinsClient {
    private val log = LoggerFactory.getLogger(javaClass)

    private val restClient: RestClient =
        restClientBuilder
            .baseUrl(properties.baseUrl.trimEnd('/'))
            .defaultHeaders { it.setBasicAuth(properties.username, properties.apiToken) }
            .build()

    /** 파라미터 이름은 입구 Job 정의(infra/jenkins/jobs/apps.groovy)와 맞춥니다. */
    override fun triggerPipeline(request: PipelineTriggerRequest): QueuedPipeline =
        call {
            val parameters =
                LinkedMultiValueMap<String, String>().apply {
                    add("APP_JOB", request.appJob)
                    add(REQUEST_ID, request.requestId)
                    add("PROJECT_ID", request.projectId.toString())
                    add("REQUESTER_ID", request.requesterId.toString())
                    add("REPO_URL", request.repoUrl)
                    add(GIT_REF, request.gitRef)
                    add("APP_TYPE", request.appType.name)
                }
            restClient
                .post()
                .uri("/job/{job}/buildWithParameters?delay=0sec", properties.dispatchJob)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(parameters)
                .exchange { _, response ->
                    if (!response.statusCode.is2xxSuccessful) throw failure("파이프라인 실행", response.statusCode)
                    QueuedPipeline(request.requestId, response.headers.location?.let(::queueItemId))
                }
        }

    override fun triggerThumbnailCapture(
        job: String,
        request: ThumbnailCaptureTrigger,
    ) = call {
        val parameters =
            LinkedMultiValueMap<String, String>().apply {
                add("PROJECT_ID", request.projectId.toString())
                add(REQUEST_ID, request.requestId)
                add("TARGET_URL", request.targetUrl)
                add("CAPTURE_TOKEN", request.captureToken)
            }
        restClient
            .post()
            .uri("/job/{job}/buildWithParameters?delay=0sec", job)
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(parameters)
            .exchange { _, response ->
                if (!response.statusCode.is2xxSuccessful) throw failure("썸네일 촬영 실행", response.statusCode)
            }
    }

    override fun triggerSecurityScan(
        job: String,
        request: SecurityScanTrigger,
    ) = call {
        val parameters =
            LinkedMultiValueMap<String, String>().apply {
                add("PUBLISH_REQUEST_ID", request.publishRequestId.toString())
                add("PROJECT_ID", request.projectId.toString())
                add("SCAN_ID", request.scanId)
                add("IMAGE_NAME", request.imageName)
                add("APP_KIND", request.appKind)
                add("REPO_URL", request.repoUrl)
                add(GIT_REF, request.gitRef)
            }
        restClient
            .post()
            .uri("/job/{job}/buildWithParameters?delay=0sec", job)
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(parameters)
            .exchange { _, response ->
                if (!response.statusCode.is2xxSuccessful) throw failure("보안 검사 실행", response.statusCode)
            }
    }

    /**
     * 대기열 → 앱 Job → 입구 Job 순서로 찾습니다. 실행은 이 순서로 옮겨 가므로, 조회하는 사이에 다음 단계로 넘어가도 놓치지 않습니다.
     * 입구 Job의 빌드는 7일, 앱 Job의 빌드는 90일 보관합니다.
     */
    override fun findRun(
        appJob: String,
        requestId: String,
    ): PipelineRun? =
        call {
            if (isQueued(requestId)) return@call PipelineRun(PipelineStatus.QUEUED)
            findAppBuild(appJob, requestId)?.let { return@call it }
            findDispatchBuild(requestId)
        }

    private fun isQueued(requestId: String): Boolean = queuedItems(requestId).isNotEmpty()

    private fun queuedItems(requestId: String): List<QueueItemJson> =
        restClient
            .get()
            .uri("/queue/api/json?tree={tree}", "items[id,actions[parameters[name,value]]]")
            .exchange { _, response ->
                if (!response.statusCode.is2xxSuccessful) throw failure("대기열 조회", response.statusCode)
                response
                    .bodyTo(QueueJson::class.java)
                    ?.items
                    .orEmpty()
                    .filter { it.parameter(REQUEST_ID) == requestId }
            }

    private fun findAppBuild(
        appJob: String,
        requestId: String,
    ): PipelineRun? {
        val build = findAppBuildJson(appJob, requestId) ?: return null
        val status = if (build.inProgress) PipelineStatus.IN_PROGRESS else finishedStatus(build.result)
        return PipelineRun(
            status = status,
            buildNumber = build.number,
            startedAt = build.timestamp?.let { OffsetDateTime.ofInstant(Instant.ofEpochMilli(it), ZoneOffset.UTC) },
            durationMs = build.duration?.takeIf { !build.inProgress },
            gitRef = build.parameter(GIT_REF),
            report = if (build.inProgress) null else findReport(appJob, build.number),
        )
    }

    /** 앱 Job을 만들거나 실행하기 전입니다. 입구 Job이 실패했을 때만 실패로 봅니다. */
    private fun findDispatchBuild(requestId: String): PipelineRun? {
        val build = findDispatchBuildJson(requestId) ?: return null
        val status =
            when {
                build.inProgress || build.result == SUCCESS -> PipelineStatus.QUEUED
                else -> finishedStatus(build.result)
            }
        return PipelineRun(status = status, gitRef = build.parameter(GIT_REF))
    }

    /** 앱 Job에서 배포 ID의 빌드를 찾습니다. */
    private fun findAppBuildJson(
        appJob: String,
        requestId: String,
    ): BuildJson? =
        restClient
            .get()
            .uri("/job/{folder}/job/{job}/api/json?tree={tree}", properties.appFolder, appJob, "allBuilds$BUILD_FIELDS")
            .exchange { _, response ->
                when {
                    response.statusCode.is2xxSuccessful -> response.bodyTo(JobJson::class.java)
                    // 첫 배포라 입구 Job이 아직 앱 Job을 만들지 않았습니다.
                    response.statusCode.value() == HttpStatus.NOT_FOUND.value() -> null
                    else -> throw failure("앱 Job 조회", response.statusCode)
                }
            }?.allBuilds
            .orEmpty()
            .firstOrNull { it.parameter(REQUEST_ID) == requestId }

    private fun findDispatchBuildJson(requestId: String): BuildJson? =
        restClient
            .get()
            .uri("/job/{job}/api/json?tree={tree}", properties.dispatchJob, "builds$BUILD_FIELDS")
            .exchange { _, response ->
                if (!response.statusCode.is2xxSuccessful) throw failure("입구 Job 조회", response.statusCode)
                response.bodyTo(JobJson::class.java)
            }?.builds
            .orEmpty()
            .firstOrNull { it.parameter(REQUEST_ID) == requestId }

    override fun readLog(
        appJob: String,
        requestId: String,
        maxBytes: Int,
    ): BuildLog? =
        call {
            val appBuild = findAppBuildJson(appJob, requestId)
            if (appBuild != null) {
                return@call consoleTail(
                    maxBytes,
                    "/job/{folder}/job/{job}/{number}/consoleText",
                    properties.appFolder,
                    appJob,
                    appBuild.number,
                )?.let { (text, truncated) -> BuildLog(appBuild.number, text, truncated) }
            }
            val dispatch = findDispatchBuildJson(requestId) ?: return@call null
            consoleTail(maxBytes, "/job/{job}/{number}/consoleText", properties.dispatchJob, dispatch.number)
                ?.let { (text, truncated) -> BuildLog(null, text, truncated) }
        }

    /** 로그를 끝까지 받되 마지막 [maxBytes]바이트만 메모리에 둡니다([LogTail]). 빌드가 지워졌으면(보관 기간 지남) null입니다. */
    private fun consoleTail(
        maxBytes: Int,
        uri: String,
        vararg variables: Any,
    ): Pair<String, Boolean>? =
        restClient
            .get()
            .uri(uri, *variables)
            .exchange { _, response ->
                when {
                    response.statusCode.is2xxSuccessful -> response.body.use { LogTail.read(it, maxBytes) }
                    response.statusCode.value() == HttpStatus.NOT_FOUND.value() -> null
                    else -> throw failure("빌드 로그 조회", response.statusCode)
                }
            }

    /**
     * 입구 Job 빌드 → 대기열 → 앱 Job 빌드 순서로 멈춥니다. 입구 Job이 멈추기 전에 앱 Job을 대기열에 넣었어도 이어서 지웁니다.
     * 중단과 대기열 취소는 멈춘 뒤 302로 빌드·대기열 페이지로 보내고, 대기열 취소는 Jenkins 버전에 따라 없는 주소로 보내 404가 오기도 합니다.
     * 그래서 2xx·3xx·404는 성공, 그 밖의 4xx와 5xx만 실패로 봅니다.
     */
    override fun cancelRun(
        appJob: String,
        requestId: String,
    ): Boolean =
        call {
            var canceled = false
            findDispatchBuildJson(requestId)?.takeIf { it.inProgress }?.let { build ->
                stop("입구 Job 빌드 중단", "/job/{job}/{number}/stop", properties.dispatchJob, build.number)
                canceled = true
            }
            queuedItems(requestId).mapNotNull { it.id }.forEach { id ->
                stop("대기열 취소", "/queue/cancelItem?id={id}", id)
                canceled = true
            }
            findAppBuildJson(appJob, requestId)?.takeIf { it.inProgress }?.let { build ->
                stop("앱 Job 빌드 중단", "/job/{folder}/job/{job}/{number}/stop", properties.appFolder, appJob, build.number)
                canceled = true
            }
            canceled
        }

    private fun stop(
        action: String,
        uri: String,
        vararg variables: Any,
    ) {
        restClient
            .post()
            .uri(uri, *variables)
            .exchange { _, response ->
                val status = response.statusCode
                val stopped = status.is2xxSuccessful || status.is3xxRedirection || status.value() == HttpStatus.NOT_FOUND.value()
                if (!stopped) throw failure(action, status)
            }
    }

    override fun deleteAppJob(appJob: String) =
        call {
            require(Regex("[a-z0-9-]+-[1-9][0-9]*").matches(appJob)) { "앱 전용 Job 이름이 아닙니다" }
            stopAppPipelines(appJob)
            stop("앱 Job 삭제", "/job/{folder}/job/{job}/doDelete", properties.appFolder, appJob)
        }

    override fun stopAppPipelines(appJob: String) =
        call {
            require(Regex("[a-z0-9-]+-[1-9][0-9]*").matches(appJob))
            // 입구 Job 대기열은 APP_JOB 파라미터로, 입구가 넘긴 앱 Job 대기열은 Job 주소로 찾는다.
            val appJobUrl = "/job/${properties.appFolder}/job/$appJob"
            val queued =
                restClient
                    .get()
                    .uri("/queue/api/json?tree={tree}", "items[id,task[url],actions[parameters[name,value]]]")
                    .retrieve()
                    .body(QueueJson::class.java)
                    ?.items
                    .orEmpty()
                    .filter {
                        it.parameter("APP_JOB") == appJob ||
                            it.task
                                ?.url
                                ?.trimEnd('/')
                                ?.endsWith(appJobUrl) == true
                    }
            queued.mapNotNull { it.id }.forEach { stop("앱 대기열 취소", "/queue/cancelItem?id={id}", it) }

            fun builds(
                uri: String,
                vararg values: Any,
            ): List<BuildJson> =
                restClient.get().uri(uri, *values).exchange { _, response ->
                    when {
                        response.statusCode.value() == 404 -> emptyList()
                        response.statusCode.is2xxSuccessful ->
                            response
                                .bodyTo(
                                    JobJson::class.java,
                                )?.let { it.allBuilds ?: it.builds }
                                .orEmpty()
                        else -> throw failure("앱 빌드 조회", response.statusCode)
                    }
                }
            val dispatch =
                builds("/job/{job}/api/json?tree={tree}", properties.dispatchJob, "allBuilds$BUILD_FIELDS")
                    .filter { it.inProgress && it.parameter("APP_JOB") == appJob }
            dispatch.forEach { stop("앱 입구 빌드 중단", "/job/{job}/{number}/stop", properties.dispatchJob, it.number) }
            val active =
                builds("/job/{folder}/job/{job}/api/json?tree={tree}", properties.appFolder, appJob, "allBuilds$BUILD_FIELDS")
                    .filter { it.inProgress }
            active.forEach { stop("앱 빌드 중단", "/job/{folder}/job/{job}/{number}/stop", properties.appFolder, appJob, it.number) }
            if (dispatch.isNotEmpty() || active.isNotEmpty()) throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }

    /** 첨부 파일이 없으면(파이프라인을 시작하기 전에 실패) null입니다. 형식이 틀려도 상태 조회는 되도록 null로 둡니다. */
    private fun findReport(
        appJob: String,
        buildNumber: Int,
    ): PipelineReport? =
        try {
            restClient
                .get()
                .uri("/job/{folder}/job/{job}/{number}/artifact/{file}", properties.appFolder, appJob, buildNumber, REPORT_FILE)
                .exchange { _, response ->
                    when {
                        response.statusCode.is2xxSuccessful -> response.bodyTo(PipelineReport::class.java)
                        response.statusCode.value() == HttpStatus.NOT_FOUND.value() -> null
                        else -> throw failure("빌드 결과 조회", response.statusCode)
                    }
                }
        } catch (e: RestClientException) {
            log.warn("빌드 결과 첨부 파일을 읽지 못했습니다. job={} build={}", appJob, buildNumber, e)
            null
        }

    /** 설정이 없거나 네트워크 오류가 나면 ERR-COMMON-07로 바꿉니다. */
    private fun <T> call(block: () -> T): T {
        if (!properties.isConfigured) {
            log.error("Jenkins 연동 설정(JENKINS_BASE_URL, JENKINS_USERNAME, JENKINS_API_TOKEN)이 없습니다.")
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
        return try {
            block()
        } catch (e: RestClientException) {
            log.error("Jenkins 호출 실패", e)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
    }

    private fun failure(
        action: String,
        status: HttpStatusCode,
    ): BusinessException {
        log.error("Jenkins {} 실패: HTTP {}", action, status.value())
        return BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
    }

    /** Jenkins는 대기열 주소(`.../queue/item/{id}/`)를 Location 헤더로 줍니다. */
    private fun queueItemId(location: URI): Long? =
        QUEUE_ITEM_PATH
            .find(location.path.orEmpty())
            ?.groupValues
            ?.get(1)
            ?.toLongOrNull()

    /** Jenkins 빌드 결과(SUCCESS, UNSTABLE, FAILURE, NOT_BUILT, ABORTED)를 배포 상태로 바꿉니다. */
    private fun finishedStatus(result: String?): PipelineStatus =
        when (result) {
            SUCCESS -> PipelineStatus.SUCCEEDED
            "ABORTED", "NOT_BUILT" -> PipelineStatus.CANCELED
            else -> PipelineStatus.FAILED
        }

    private companion object {
        const val REQUEST_ID = "REQUEST_ID"
        const val GIT_REF = "GIT_REF"
        const val SUCCESS = "SUCCESS"
        const val REPORT_FILE = "pipeline-result.json"
        const val BUILD_FIELDS = "[number,result,inProgress,timestamp,duration,actions[parameters[name,value]]]"
        val QUEUE_ITEM_PATH = Regex("/queue/item/(\\d+)/?$")

        /**
         * 리다이렉트를 따라가지 않는 요청 팩토리입니다. 중단·대기열 취소의 302를 따라가면 빌드 페이지 요청이 403이 되어
         * 실제로는 멈췄는데도 실패로 보입니다. 나머지 호출(실행·조회)은 리다이렉트 없이 바로 응답합니다.
         */
        fun noRedirectRequestFactory() =
            JdkClientHttpRequestFactory(
                HttpClient
                    .newBuilder()
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .connectTimeout(Duration.ofSeconds(5))
                    .build(),
            ).apply { setReadTimeout(Duration.ofSeconds(30)) }
    }
}

/** 긴 빌드 로그의 뒷부분만 읽습니다. 실패 원인은 대개 로그 끝에 있습니다. */
internal object LogTail {
    /**
     * [input]을 끝까지 읽고 마지막 [maxBytes]바이트를 UTF-8 문자열로 돌려줍니다. 두 번째 값은 앞부분을 잘랐는지입니다.
     * 잘랐으면 첫 줄바꿈까지(잘린 줄과 반쯤 잘린 UTF-8 글자)를 버립니다.
     */
    fun read(
        input: InputStream,
        maxBytes: Int,
    ): Pair<String, Boolean> {
        require(maxBytes > 0) { "maxBytes는 0보다 커야 합니다." }
        val ring = ByteArray(maxBytes)
        val buffer = ByteArray(8_192)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            var offset = 0
            while (offset < read) {
                val position = (total % maxBytes).toInt()
                val length = minOf(read - offset, maxBytes - position)
                System.arraycopy(buffer, offset, ring, position, length)
                offset += length
                total += length
            }
        }
        if (total <= maxBytes) return String(ring, 0, total.toInt(), Charsets.UTF_8) to false
        val start = (total % maxBytes).toInt()
        val text = String(ring.copyOfRange(start, maxBytes) + ring.copyOfRange(0, start), Charsets.UTF_8)
        val firstLineEnd = text.indexOf('\n')
        return (if (firstLineEnd >= 0) text.substring(firstLineEnd + 1) else text) to true
    }
}

/** Jenkins API 응답 중 쓰는 필드만 받습니다. 빌드 파라미터는 actions 안의 ParametersAction에 있습니다. */
@JsonIgnoreProperties(ignoreUnknown = true)
internal data class QueueJson(
    val items: List<QueueItemJson> = emptyList(),
)

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class QueueItemJson(
    val id: Long? = null,
    val task: QueueTaskJson? = null,
    override val actions: List<ActionJson?> = emptyList(),
) : HasParameters

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class QueueTaskJson(
    val url: String? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class JobJson(
    val allBuilds: List<BuildJson>? = null,
    val builds: List<BuildJson>? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class BuildJson(
    val number: Int,
    val result: String? = null,
    val inProgress: Boolean = false,
    val timestamp: Long? = null,
    val duration: Long? = null,
    override val actions: List<ActionJson?> = emptyList(),
) : HasParameters

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class ActionJson(
    val parameters: List<ParameterJson>? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class ParameterJson(
    val name: String,
    val value: Any? = null,
)

internal interface HasParameters {
    val actions: List<ActionJson?>

    fun parameter(name: String): String? =
        actions
            .asSequence()
            .flatMap { it?.parameters.orEmpty() }
            .firstOrNull { it.name == name }
            ?.value
            ?.toString()
}
