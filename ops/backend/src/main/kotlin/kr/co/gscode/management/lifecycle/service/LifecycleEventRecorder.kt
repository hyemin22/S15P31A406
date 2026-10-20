package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.lifecycle.domain.LifecycleEvent
import kr.co.gscode.management.lifecycle.repository.LifecycleEventRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/**
 * 정리 기록을 남긴다. 기록은 상태 판정의 근거이므로 상태 변경·알림 저장과 같은 트랜잭션에서 남겨야 한다
 * (예: `OWNER_NOTIFIED`와 `notification` 행은 함께 커밋, 기능 명세서 9.3.2).
 *
 * 작업 결과(성공·`*_FAILED`)는 시작 기록(`*_STARTED`)과 같은 수행자로 남긴다(자동이면 null). 자동 중지 실패 횟수를 이 값으로 센다.
 */
@Service
class LifecycleEventRecorder(
    private val lifecycleEventRepository: LifecycleEventRepository,
) {
    /**
     * 기록 한 건을 저장한다. 호출한 쪽의 트랜잭션 안에서만 쓸 수 있다.
     *
     * @param event 남길 기록
     * @return ID와 기록 일시가 채워진 기록
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun record(event: LifecycleEvent): LifecycleEvent = lifecycleEventRepository.saveAndFlush(event)
}
