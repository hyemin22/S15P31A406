package kr.co.gscode.deployment.argocd

import java.time.Duration
import java.time.OffsetDateTime

/**
 * 배포 플랫폼이 쓰는 Argo CD API입니다. 개발 배포가 클러스터에 반영됐는지(DEP-06) 읽기만 합니다.
 * 호출에 실패하면 ERR-COMMON-07(502)을 던집니다.
 */
interface ArgoCdClient {
    /** Argo CD를 쓸 수 있게 설정됐는지입니다. 아니면 개발 배포 진행 상황을 Jenkins만으로 판단합니다. */
    val isEnabled: Boolean

    /** Application의 지금 상태입니다. 없거나(ApplicationSet이 아직 만들지 않음) 읽을 권한이 없으면 null입니다. */
    fun findApplication(name: String): ArgoApplication?

    /** Application이 배포 정의 저장소를 바로 다시 읽게 합니다. 실패해도 다음 주기에 반영되므로 예외를 던지지 않습니다. */
    fun refresh(name: String)

    /**
     * Application이 만든 Job([jobName])의 pod 중 마지막 것에서 [container] 컨테이너(initContainer 포함)의 상태를 읽습니다.
     * 앱 DB 마이그레이션 Job(`<release>-migrate`, ADR 0035 4절)의 걸린 시간과 실패를 보는 데 씁니다. Job·pod가 없거나 읽지 못하면 null입니다.
     */
    fun findJobContainer(
        application: String,
        jobName: String,
        container: String,
    ): JobContainerState? = null

    /**
     * Application이 만든 pod 중 Job이 만들지 않은 pod(앱 pod)의 대기 사유입니다. 이미지를 받지 못하거나(`ImagePullBackOff`, `ErrImagePull`,
     * `InvalidImageName`) 계속 다시 시작하는(`CrashLoopBackOff`) pod만 돌려줍니다. 운영 관리 재시작의 기동 실패 감지(S15P31A406-398)에 씁니다.
     * 읽지 못하면 빈 목록입니다.
     */
    fun findPodProblems(application: String): List<PodProblem> = emptyList()

    /** pod 컨테이너 로그의 끝 [tailLines]줄입니다. 읽을 권한(Argo CD RBAC `logs, get`)이 없거나 실패하면 null입니다. */
    fun readLogs(
        application: String,
        namespace: String,
        podName: String,
        container: String,
        tailLines: Int,
    ): String? = null
}

/** Application 상태입니다. 값은 Argo CD의 문자열 그대로입니다(`Synced`, `OutOfSync` / `Healthy`, `Progressing`, `Degraded` 등). */
data class ArgoApplication(
    val syncStatus: String?,
    /** 마지막으로 비교·동기화한 배포 정의 저장소의 커밋입니다. */
    val syncRevision: String?,
    val healthStatus: String?,
    /** 마지막 동기화 작업의 결과(`Running`, `Succeeded`, `Failed`, `Error`, `Terminating`)입니다. 작업한 적이 없으면 null입니다. */
    val operationPhase: String? = null,
    /** 마지막 동기화 작업이 대상으로 한 커밋입니다. */
    val operationRevision: String? = null,
    /** 마지막 동기화 작업을 시작한 시각입니다. */
    val operationStartedAt: OffsetDateTime? = null,
    /** 마지막 동기화 작업의 결과 메시지입니다(실패 원인 등). */
    val operationMessage: String? = null,
) {
    val isSynced: Boolean
        get() = syncStatus == "Synced"

    val isHealthy: Boolean
        get() = healthStatus == "Healthy"

    val isDegraded: Boolean
        get() = healthStatus == "Degraded"

    /** 마지막 동기화 작업이 실패했는지입니다(PreSync 훅 Job 실패 등). */
    val isOperationFailed: Boolean
        get() = operationPhase == "Failed" || operationPhase == "Error"
}

/** Job pod 컨테이너 하나의 상태입니다. 시각은 Kubernetes가 남긴 컨테이너 시작·종료 시각입니다. */
data class JobContainerState(
    val namespace: String,
    val podName: String,
    val startedAt: OffsetDateTime?,
    val finishedAt: OffsetDateTime?,
    /** 끝났으면 종료 코드, 아직 돌고 있으면 null입니다. */
    val exitCode: Int?,
) {
    val isFinished: Boolean
        get() = exitCode != null

    val isSucceeded: Boolean
        get() = exitCode == 0

    /** 성공해서 시작·종료 시각이 모두 있으면 걸린 시간입니다. */
    val duration: Duration?
        get() = if (isSucceeded && startedAt != null && finishedAt != null) Duration.between(startedAt, finishedAt) else null
}

/** 앱 pod 하나의 문제입니다. [reason]은 Kubernetes의 컨테이너 대기 사유(`CrashLoopBackOff` 등) 그대로입니다. */
data class PodProblem(
    val podName: String,
    val reason: String,
) {
    companion object {
        /** 기다려도 풀리지 않는 대기 사유입니다. 이미지 받기 실패와 반복 재시작입니다. */
        val FATAL_REASONS = setOf("CrashLoopBackOff", "ImagePullBackOff", "ErrImagePull", "InvalidImageName")
    }
}
