package kr.co.gscode.deployment.project.repository

import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppStatus
import org.springframework.data.jpa.repository.JpaRepository

interface AppRepository : JpaRepository<App, Long> {
    fun existsByNameAndStatusNot(
        name: String,
        status: AppStatus,
    ): Boolean

    fun existsByDomainAndStatusNot(
        domain: String,
        status: AppStatus,
    ): Boolean

    fun countByOwnerIdAndStatusNot(
        ownerId: Long,
        status: AppStatus,
    ): Long
}
