package kr.co.gscode.management.lifecycle.client

import kr.co.gscode.management.health.domain.AppEnv

/**
 * 배포 플랫폼의 런타임 제어 내부 API(API 명세서 "다른 모듈에 필요한 API", 기능 명세서 9.4.4).
 * 사용자 앱은 Argo CD가 배포하므로 운영 관리는 클러스터 자원을 직접 바꾸지 않고 이 API로 요청한다.
 * 모든 요청은 같은 요청을 두 번 보내도 안전해야 하고(멱등), 실패하면 예외를 던진다.
 *
 * 앱 주소를 여닫는 서빙 전환은 두지 않는다. 인증 서버가 정리 기록(`lifecycle_event`)과 `app.status`로 중지 중·중지된 앱을 닫는다(기능 명세 미결 18).
 */
interface DeploymentRuntimeClient {
    /** 시작 이벤트에 묶인 실행 변경. 이전 가짜 구현은 기존 호출로 위임한다. */
    fun setExecution(
        projectId: Long,
        env: AppEnv,
        running: Boolean,
        operationId: Long,
    ) = setExecution(projectId, env, running)

    /** 시작 이벤트에 묶인 심사 취소. */
    fun cancelReview(
        projectId: Long,
        reason: String,
        actorId: Long?,
        operationId: Long,
    ) = cancelReview(projectId, reason, actorId)

    /** 실행 정지의 실제 반영을 확인하고 DB 접속을 차단한다. 미반영이면 실패해 재시도한다. */
    fun quiesceApp(
        projectId: Long,
        operationId: Long,
    ) {
        error("앱 실행 정지 확인 클라이언트가 설정되지 않았습니다")
    }

    /** 백업을 검증한 뒤 앱 DB·역할·접속 수단을 삭제한다. */
    fun deleteAppDatabases(
        projectId: Long,
        backupKey: String?,
        operationId: Long,
    ) {
        error("앱 DB 삭제 클라이언트가 설정되지 않았습니다")
    }

    /** 보존된 배포 정의가 참조하는 원래 DB 이름과 권한을 복원한다. */
    fun restoreAppDatabases(
        projectId: Long,
        backupKey: String,
        operationId: Long,
    ) {
        error("앱 DB 복구 클라이언트가 설정되지 않았습니다")
    }

    /** 저장소·이미지·백업을 포함한 앱 전용 리소스를 최종 삭제한다. */
    fun purgeApp(
        projectId: Long,
        operationId: Long,
    ) {
        error("앱 최종 삭제 클라이언트가 설정되지 않았습니다")
    }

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
     * 앱의 실행 자원을 두 환경 모두 지운다(최종 정리 9.3.14). 배포 정의의 앱 디렉터리(pod와 주소), 정적 앱 파일, 앱 환경 변수를 지우고,
     * 앱 데이터·이미지·저장소는 남긴다. 비활성(`DISPOSED`) 앱도 지운다. 이미 없으면 그대로 성공한다.
     *
     * @param projectId 앱 ID
     */
    fun deleteResources(projectId: Long)

    /**
     * `FE_BE_DB` 앱의 DB 볼륨을 지운다(비활성화). 이미 없으면 그대로 성공한다.
     *
     * @param projectId 앱 ID
     */
    fun deleteDataVolume(projectId: Long)

    /**
     * 앱 설정·비밀정보를 지운다(최종 정리). 이미 없으면 그대로 성공한다.
     *
     * @param projectId 앱 ID
     */
    fun deleteConfig(projectId: Long)
}
