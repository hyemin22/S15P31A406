package kr.co.gscode.management.publish.repository

import kr.co.gscode.management.publish.domain.PublishRequestDataSource
import kr.co.gscode.management.publish.domain.PublishRequestDataSourceId
import org.springframework.data.jpa.repository.JpaRepository

interface PublishRequestDataSourceRepository : JpaRepository<PublishRequestDataSource, PublishRequestDataSourceId>
