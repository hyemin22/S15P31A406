package kr.co.gscode.deployment.datasource.repository

import kr.co.gscode.deployment.datasource.domain.DataSource
import org.springframework.data.jpa.repository.JpaRepository

interface DataSourceRepository : JpaRepository<DataSource, Long>
