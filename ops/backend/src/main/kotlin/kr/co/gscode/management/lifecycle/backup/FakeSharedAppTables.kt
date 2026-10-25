package kr.co.gscode.management.lifecycle.backup

import kr.co.gscode.management.global.fake.FakeImplementation
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component

/**
 * 기본 로컬 모드의 가짜 삭제. 실제 삭제는 OPS_SHARED_TABLES_MODE=jdbc로 명시한다.
 */
@Component
@ConditionalOnProperty(prefix = "gscode.backup", name = ["shared-tables-mode"], havingValue = "fake", matchIfMissing = true)
@FakeImplementation("S15P31A406-126 공용 DB 관리 계정")
class FakeSharedAppTables : SharedAppTables {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun drop(appId: Long) {
        log.warn("[가짜 공용 DB] 앱 전용 테이블을 실제로 지우지 않습니다. appId={}", appId)
    }
}
