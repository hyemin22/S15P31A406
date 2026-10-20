package kr.co.gscode.management.health.repository

import kr.co.gscode.management.health.domain.AppHealth
import kr.co.gscode.management.health.domain.AppHealthId
import org.springframework.data.jpa.repository.JpaRepository

interface AppHealthRepository : JpaRepository<AppHealth, AppHealthId>
