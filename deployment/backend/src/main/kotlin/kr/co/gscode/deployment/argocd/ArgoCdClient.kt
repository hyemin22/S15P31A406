package kr.co.gscode.deployment.argocd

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
}

/** Application 상태입니다. 값은 Argo CD의 문자열 그대로입니다(`Synced`, `OutOfSync` / `Healthy`, `Progressing`, `Degraded` 등). */
data class ArgoApplication(
    val syncStatus: String?,
    /** 마지막으로 비교·동기화한 배포 정의 저장소의 커밋입니다. */
    val syncRevision: String?,
    val healthStatus: String?,
) {
    val isSynced: Boolean
        get() = syncStatus == "Synced"

    val isHealthy: Boolean
        get() = healthStatus == "Healthy"

    val isDegraded: Boolean
        get() = healthStatus == "Degraded"
}
