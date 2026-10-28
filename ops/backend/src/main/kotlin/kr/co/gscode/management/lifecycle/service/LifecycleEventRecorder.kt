package kr.co.gscode.management.lifecycle.service

import jakarta.persistence.EntityManager
import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.lifecycle.domain.LifecycleEvent
import kr.co.gscode.management.lifecycle.domain.LifecycleEventType
import kr.co.gscode.management.lifecycle.repository.LifecycleEventRepository
import kr.co.gscode.management.member.domain.Member
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/**
 * 정리 기록을 남긴다. 기록은 상태 판정의 근거이므로 상태 변경·알림 저장과 같은 트랜잭션에서 남겨야 한다
 * (예: `OWNER_NOTIFIED`와 `notification` 행은 함께 커밋, 기능 명세서 9.3.2).
 *
 * 작업 결과(성공·`*_FAILED`)는 시작 기록(`*_STARTED`)과 같은 수행자로 남긴다(자동이면 null). 자동 중지 실패 횟수를 이 값으로 센다.
 *
 * 기록을 남기면 인증 서버에 앱 정보가 바뀌었다고 알린다(`pg_notify('gscode_access_changed', 'apps')`, 커밋된 뒤에만 전달).
 * 인증 서버는 앱 상태와 중지 진행 여부로 앱 주소를 여닫으므로, 중지 시작·결과·상태 변경이 캐시 수명(30초)을 기다리지 않고 바로 반영된다.
 */
@Service
class LifecycleEventRecorder(
    private val lifecycleEventRepository: LifecycleEventRepository,
    private val entityManager: EntityManager,
    private val jdbcClient: JdbcClient,
) {
    /**
     * 기록 한 건을 저장한다. 호출한 쪽의 트랜잭션 안에서만 쓸 수 있다.
     *
     * @param event 남길 기록
     * @return ID와 기록 일시가 채워진 기록
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun record(event: LifecycleEvent): LifecycleEvent {
        val saved = lifecycleEventRepository.saveAndFlush(event)
        jdbcClient.sql("SELECT pg_notify('gscode_access_changed', 'apps')").query().listOfRows()
        return saved
    }

    /**
     * 앱·수행자 ID로 기록 한 건을 저장한다. 엔티티를 읽지 않고 참조만 건다. 호출한 쪽의 트랜잭션 안에서만 쓸 수 있다.
     *
     * @param appId 앱 ID
     * @param type 기록 종류
     * @param actorId 수행자 ID. 시스템이면 null
     * @param detail 사유·원인 등 사람이 읽는 설명
     * @param failedStep 실패 단계(`*_FAILED`만)
     * @param backupKey 백업 S3 키(`DISPOSED`, 백업 뒤 실패한 `DISPOSE_FAILED`)
     * @return ID와 기록 일시가 채워진 기록
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun record(
        appId: Long,
        type: LifecycleEventType,
        actorId: Long?,
        detail: String? = null,
        failedStep: String? = null,
        backupKey: String? = null,
    ): LifecycleEvent =
        record(
            LifecycleEvent(
                app = entityManager.getReference(App::class.java, appId),
                type = type,
                actor = actorId?.let { entityManager.getReference(Member::class.java, it) },
                detail = detail,
                backupKey = backupKey,
                failedStep = failedStep,
            ),
        )
}
