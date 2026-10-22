package kr.co.gscode.management.app.repository

import kr.co.gscode.management.app.domain.AppDataSource
import kr.co.gscode.management.app.domain.AppDataSourceId
import org.springframework.data.jpa.repository.JpaRepository

interface AppDataSourceRepository : JpaRepository<AppDataSource, AppDataSourceId>
