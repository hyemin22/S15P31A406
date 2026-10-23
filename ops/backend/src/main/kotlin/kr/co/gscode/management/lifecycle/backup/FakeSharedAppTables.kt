package kr.co.gscode.management.lifecycle.backup

import kr.co.gscode.management.global.fake.FakeImplementation
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * 실제 백업(S15P31A406-126)과 함께 공용 DB 관리 계정을 쓰기 전까지 쓰는 가짜. 테이블을 지우지 않고 로그만 남긴다. 실제 구현을 만들면 지운다.
 */
@Component
@FakeImplementation("S15P31A406-126 공용 DB 관리 계정")
class FakeSharedAppTables : SharedAppTables {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun drop(appId: Long) {
        log.warn("[가짜 공용 DB] 앱 전용 테이블을 실제로 지우지 않습니다. appId={}", appId)
    }
}
