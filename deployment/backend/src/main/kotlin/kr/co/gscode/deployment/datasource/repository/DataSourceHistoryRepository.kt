package kr.co.gscode.deployment.datasource.repository

import kr.co.gscode.deployment.datasource.domain.DataSourceHistory
import org.springframework.data.jpa.repository.JpaRepository

interface DataSourceHistoryRepository : JpaRepository<DataSourceHistory, Long>
