package kr.co.gscode.management.app.repository

import kr.co.gscode.management.app.domain.App
import org.springframework.data.jpa.repository.JpaRepository

interface AppRepository : JpaRepository<App, Long>
