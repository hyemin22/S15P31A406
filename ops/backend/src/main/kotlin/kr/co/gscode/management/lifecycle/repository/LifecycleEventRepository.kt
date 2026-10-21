package kr.co.gscode.management.lifecycle.repository

import kr.co.gscode.management.lifecycle.domain.LifecycleEvent
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository

interface LifecycleEventRepository : JpaRepository<LifecycleEvent, Long> {
    /** 앱의 정리 기록을 수행자와 함께 조회합니다(처리 이력 OPS-11). */
    @EntityGraph(attributePaths = ["actor"])
    fun findByAppId(
        appId: Long,
        pageable: Pageable,
    ): Page<LifecycleEvent>
}
