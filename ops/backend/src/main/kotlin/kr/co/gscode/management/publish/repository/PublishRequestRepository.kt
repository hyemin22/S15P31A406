package kr.co.gscode.management.publish.repository

import kr.co.gscode.management.publish.domain.PublishRequest
import org.springframework.data.jpa.repository.JpaRepository

interface PublishRequestRepository : JpaRepository<PublishRequest, Long>
