package kr.co.gscode.management.datasource.repository

import kr.co.gscode.management.datasource.domain.DataSource
import org.springframework.data.jpa.repository.JpaRepository

interface DataSourceRepository : JpaRepository<DataSource, Long>
