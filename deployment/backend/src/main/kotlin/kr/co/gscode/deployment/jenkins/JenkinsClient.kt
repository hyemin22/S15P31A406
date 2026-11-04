package kr.co.gscode.deployment.jenkins

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import kr.co.gscode.deployment.project.domain.AppType
import java.time.OffsetDateTime

/**
 * 배포 플랫폼이 쓰는 Jenkins API입니다. 호출에 실패하면 ERR-COMMON-07(502)을 던집니다.
 * 배포 기록은 Jenkins 빌드 기록이 원본입니다. 플랫폼은 배포 ID([PipelineTriggerRequest.requestId])를 빌드 파라미터로 넘기고, 그 값으로 다시 찾습니다.
 */
interface JenkinsClient {
    /** 앱의 대기·실행 중인 모든 빌드를 멈춘다. 종료 반영 전이면 실패해 재시도한다. */
    fun stopAppPipelines(appJob: String) {
        error("앱 빌드 전체 중단 구현이 없습니다")
    }

    /** 최종 삭제 때 앱 전용 Job을 지운다. 이미 없으면 성공한다. */
    fun deleteAppJob(appJob: String) {
        error("앱 Job 삭제 구현이 없습니다")
    }

    /**
     * 입구 Job(gscode-dispatch)을 실행 대기열에 넣습니다. 입구 Job이 앱 Job([PipelineTriggerRequest.appJob])을 만들거나 갱신한 뒤 실행합니다.
     * 파이프라인이 끝나면 Jenkins가 웹훅(HOOK-01)으로 배포 ID와 결과를 보냅니다.
     */
    fun triggerPipeline(request: PipelineTriggerRequest): QueuedPipeline

    /** 배포 ID로 실행을 찾습니다. 대기열, 앱 Job의 빌드, 입구 Job의 빌드 순서로 찾고, 어디에도 없으면 null입니다. */
    fun findRun(
        appJob: String,
        requestId: String,
    ): PipelineRun?

    /**
     * 배포 ID 실행의 빌드 로그(consoleText) 뒷부분을 [maxBytes]바이트까지 읽습니다(DEP-10). 앱 Job의 빌드가 없으면 입구 Job의 빌드 로그를 읽습니다.
     * 대기열에만 있거나 어디에도 없으면 null입니다. 비밀값은 Jenkins가 가린 그대로이므로, 화면에 보내기 전에 호출하는 쪽이 한 번 더 가립니다.
     */
    fun readLog(
        appJob: String,
        requestId: String,
        maxBytes: Int,
    ): BuildLog?

    /**
     * 배포 ID의 실행을 멈춥니다(DEP-16). 실행 중인 입구 Job·앱 Job 빌드는 중단하고, 대기열 항목은 지웁니다. 멈춘 것이 있으면 true입니다.
     * 중단한 앱 Job 빌드도 파이프라인 마지막에 웹훅(HOOK-01)을 결과 ABORTED로 보냅니다.
     */
    fun cancelRun(
        appJob: String,
        requestId: String,
    ): Boolean

    /**
     * 썸네일 촬영 Job([job])을 실행 대기열에 넣습니다(S15P31A406-261, ADR 0029). 촬영 토큰은 Job의 비밀번호 파라미터라 빌드 기록에 남지 않습니다.
     * Job이 찍은 이미지를 썸네일 웹훅(HOOK-03)으로 올립니다.
     */
    fun triggerThumbnailCapture(
        job: String,
        request: ThumbnailCaptureTrigger,
    )

    /** 공개 요청 보안 검사 Job([job])을 실행 대기열에 넣습니다(ADR 0047 결정 2). Job이 검사 결과를 HOOK-05로 보냅니다. */
    fun triggerSecurityScan(
        job: String,
        request: SecurityScanTrigger,
    )
}

/**
 * 공개 요청 보안 검사 Job(`gscode-security-scan`)의 파라미터입니다(ADR 0047 결정 2). 이름은 infra/jenkins의 Job 정의와 맞춥니다.
 * Job은 공개할 산출물과 그 커밋의 의존성 잠금 파일을 Trivy로 검사해 결과를 HOOK-05로 보냅니다.
 */
data class SecurityScanTrigger(
    val publishRequestId: Long,
    val projectId: Long,
    /** 이 검사 실행의 ID(소문자 16진수 32자리)입니다. HOOK-05로 그대로 돌아옵니다. */
    val scanId: String,
    /** 공개할 산출물(`publish_request.image_name`, digest 고정)입니다. 컨테이너 앱은 이미지, 정적 앱은 OCI 아티팩트입니다. */
    val imageName: String,
    /** `container` 또는 `static`입니다. */
    val appKind: String,
    /** GitLab 저장소 Clone 주소입니다. */
    val repoUrl: String,
    /** 공개할 산출물을 빌드한 커밋 SHA입니다. */
    val gitRef: String,
)

/** 썸네일 촬영 Job의 파라미터입니다. 이름은 infra/jenkins/jobs/apps.groovy의 gscode-thumbnail과 맞춥니다. */
class ThumbnailCaptureTrigger(
    val projectId: Long,
    /** 찍을 확인용 배포의 배포 ID입니다. 웹훅으로 그대로 돌아옵니다. */
    val requestId: String,
    /** 확인용 주소(`https://<도메인>.dev.<기본 도메인>/`)입니다. */
    val targetUrl: String,
    /** 이 앱의 확인용 호스트에서만 10분 동안 쓸 수 있는 촬영 토큰입니다. 로그에 남기지 않습니다. */
    val captureToken: String,
) {
    override fun toString() = "ThumbnailCaptureTrigger(projectId=$projectId, requestId=$requestId, targetUrl=$targetUrl)"
}

/** 빌드 로그입니다. [buildNumber]는 앱 Job의 빌드 번호이고, 입구 Job의 로그면 null입니다. */
data class BuildLog(
    val buildNumber: Int?,
    val text: String,
    /** 로그가 길어 뒷부분만 담았으면 true입니다. */
    val truncated: Boolean,
)

data class PipelineTriggerRequest(
    /** apps 폴더 안의 앱 Job 이름입니다. */
    val appJob: String,
    /** 이 실행을 가리키는 배포 ID입니다. Jenkins가 웹훅으로 그대로 돌려줍니다. */
    val requestId: String,
    val projectId: Long,
    val requesterId: Long,
    /** GitLab 저장소 Clone 주소입니다. */
    val repoUrl: String,
    /** 빌드할 브랜치 이름 또는 커밋 SHA입니다. */
    val gitRef: String,
    /** 앱 타입입니다. 파이프라인은 이 값으로 빌드 방식(정적 앱, 컨테이너 앱)을 고르고 저장소의 gscode.yaml과 맞는지 검사합니다. */
    val appType: AppType,
)

data class QueuedPipeline(
    val requestId: String,
    /** Jenkins 대기열 항목 번호입니다. 응답에 대기열 주소가 없으면 null입니다. */
    val queueItemId: Long?,
)

/** Jenkins에서 찾은 실행 한 건입니다. 앱 Job이 빌드를 시작하기 전에는 빌드 정보가 비어 있습니다. */
data class PipelineRun(
    val status: PipelineStatus,
    val buildNumber: Int? = null,
    val startedAt: OffsetDateTime? = null,
    val durationMs: Long? = null,
    /** 빌드 파라미터 GIT_REF입니다. */
    val gitRef: String? = null,
    /** 끝난 빌드의 첨부 파일(pipeline-result.json)입니다. 진행 중이거나 첨부 파일이 없으면 null입니다. */
    val report: PipelineReport? = null,
)

/**
 * 배포 상태입니다. 입구 Job과 앱 Job의 대기·실행·결과를 합쳐 하나로 봅니다.
 * 앱 Job이 빌드를 시작하기 전(대기열, 입구 Job 실행 중)은 [QUEUED]입니다.
 */
enum class PipelineStatus { QUEUED, IN_PROGRESS, SUCCEEDED, FAILED, CANCELED }

/**
 * 파이프라인이 끝날 때 남기는 결과(빌드 첨부 파일 pipeline-result.json)입니다.
 * 필드는 infra/jenkins/pipelines/gscode-pipeline.Jenkinsfile의 reportResult()와 맞춥니다.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class PipelineReport(
    val commitSha: String? = null,
    val imageName: String? = null,
    val stages: List<StageReport> = emptyList(),
    val failures: List<PipelineFailure> = emptyList(),
    /** 빌드를 막지 않은 경고(Lint 경고, MEDIUM 이하 취약점 등, ADR 0047)입니다. 항목은 [failures]와 같은 모양이고 앞 100건까지만 있습니다. */
    val warnings: List<PipelineFailure> = emptyList(),
    /** 자르기 전 경고 전체 건수입니다. 이 필드가 생기기 전 결과 파일이면 null입니다. */
    val warningCount: Int? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class PipelineFailure(
    val ruleId: String? = null,
    val title: String,
    val location: FailureLocation? = null,
    val detail: String? = null,
    val fixRequest: String? = null,
    val secretExposed: Boolean = false,
)

data class FailureLocation(
    val path: String,
    val line: Int? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class StageReport(
    val name: String,
    val status: StageStatus,
    /** 실행하지 않은 단계(NOT_RUN)는 null입니다. */
    val durationMs: Long? = null,
)

/**
 * 단계 결과입니다. 앞 단계가 실패하거나 중단되면 뒤 단계는 [NOT_RUN]입니다.
 * [IN_PROGRESS]는 Jenkins가 아니라 플랫폼이 붙이는 개발 배포 단계(Argo CD 반영)가 아직 끝나지 않았을 때만 씁니다.
 */
enum class StageStatus { SUCCESS, FAILURE, ABORTED, NOT_RUN, IN_PROGRESS }
