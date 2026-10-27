package kr.co.gscode.management.lifecycle.client

import kr.co.gscode.management.health.domain.AppEnv

/**
 * 배포 플랫폼의 런타임 제어 내부 API(API 명세서 "다른 모듈에 필요한 API", 기능 명세서 9.4.4).
 * 사용자 앱은 Argo CD가 배포하므로 운영 관리는 클러스터 자원을 직접 바꾸지 않고 이 API로 요청한다.
 * 모든 요청은 같은 요청을 두 번 보내도 안전해야 하고(멱등), 실패하면 예외를 던진다.
 */
interface DeploymentRuntimeClient {
    /**
     * 승인 대기 중인 공개 요청을 취소(`CANCELED`)로 끝낸다. 요청자의 심사 회수(DEP-05)와 같은 상태이고, 심사 판정이 아니라
     * 승인자(`reviewer_id`)는 비운다. 반려(옛 APR-05)는 없앴다(S15P31A406-289).
     *
     * @param projectId 앱 ID
     * @param reason 취소 사유. 배포 플랫폼이 기록과 요청자 안내에 쓴다
     * @param actorId 중지를 수행한 관리자. 시스템이면 null
     */
    fun cancelReview(
        projectId: Long,
        reason: String,
        actorId: Long?,
    )

    /**
     * 환경의 서빙을 바꾼다.
     *
     * @param projectId 앱 ID
     * @param env 환경
     * @param mode 정상 서빙 또는 중지 안내 화면
     */
    fun switchServing(
        projectId: Long,
        env: AppEnv,
        mode: ServingMode,
    )

    /**
     * 환경의 실행을 멈추거나 재개한다. 멈추면 replicas 0, 재개하면 배포 설정의 replicas로 돌린다.
     *
     * @param projectId 앱 ID
     * @param env 환경
     * @param running 재개면 true, 정지면 false
     */
    fun setExecution(
        projectId: Long,
        env: AppEnv,
        running: Boolean,
    )

    /**
     * 환경의 실행 자원을 지운다(보관). 컨테이너 앱은 실행 자원, 정적 앱은 S3의 정적 파일을 지우고, 데이터 볼륨·설정·이미지는 남긴다.
     * 이미 없으면 그대로 성공한다.
     *
     * @param projectId 앱 ID
     * @param env 환경
     */
    fun deleteResources(
        projectId: Long,
        env: AppEnv,
    )

    /**
     * 보존된 이미지·아티팩트·설정으로 환경의 실행 자원을 다시 만든다(보관 복구). 정적 앱은 아티팩트를 S3에 다시 배포한다.
     * 실행 자원은 배포 설정의 replicas로 뜨고, 서빙은 바꾸지 않는다. 이미 있으면 그대로 성공한다.
     *
     * @param projectId 앱 ID
     * @param env 환경
     */
    fun redeploy(
        projectId: Long,
        env: AppEnv,
    )

    /**
     * `FE_BE_DB` 앱의 DB 볼륨을 지운다(폐기). 이미 없으면 그대로 성공한다.
     *
     * @param projectId 앱 ID
     */
    fun deleteDataVolume(projectId: Long)

    /**
     * 앱 설정·비밀정보를 지운다(폐기). 이미 없으면 그대로 성공한다.
     *
     * @param projectId 앱 ID
     */
    fun deleteConfig(projectId: Long)

    /**
     * 환경별 서빙 상태를 조회한다.
     *
     * @param projectId 앱 ID
     * @return 배포가 있는 환경의 서빙 상태
     */
    fun servingOf(projectId: Long): Map<AppEnv, ServingMode>
}

/** 서빙 상태. `STOPPED_NOTICE`면 주소가 중지 안내 화면(COM-04)을 보여 준다. */
enum class ServingMode {
    NORMAL,
    STOPPED_NOTICE,
}
