package kr.co.gscode.management.lifecycle.repository

import kr.co.gscode.management.lifecycle.domain.LifecycleEvent
import org.springframework.data.jpa.repository.JpaRepository

interface LifecycleEventRepository : JpaRepository<LifecycleEvent, Long>
