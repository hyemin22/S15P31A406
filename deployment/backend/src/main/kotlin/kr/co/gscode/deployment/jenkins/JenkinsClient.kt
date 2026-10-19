package kr.co.gscode.deployment.jenkins

/**
 * 배포 플랫폼이 쓰는 Jenkins API입니다. 호출에 실패하면 ERR-COMMON-07(502)을 던집니다.
 * 파이프라인이 끝나면 Jenkins가 웹훅(HOOK-01)으로 [QueuedPipeline.requestId]와 결과를 보냅니다.
 */
interface JenkinsClient {
    /** 파이프라인 Job을 실행 대기열에 넣습니다. Jenkins는 요청을 받은 뒤 비동기로 실행합니다. */
    fun triggerPipeline(request: PipelineTriggerRequest): QueuedPipeline
}

data class PipelineTriggerRequest(
    val projectId: Long,
    /** GitLab 저장소 Clone 주소입니다. */
    val repoUrl: String,
    /** 빌드할 브랜치 이름 또는 커밋 SHA입니다. */
    val gitRef: String,
)

data class QueuedPipeline(
    /** 이 실행을 가리키는 ID입니다. Jenkins가 웹훅으로 그대로 돌려줍니다. */
    val requestId: String,
    /** Jenkins 대기열 항목 번호입니다. 응답에 대기열 주소가 없으면 null입니다. */
    val queueItemId: Long?,
)
