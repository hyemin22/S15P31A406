package kr.co.gscode.deployment.deploy

import kr.co.gscode.deployment.deploy.service.DevAppDatabaseSettings
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `gscode.yaml`의 마이그레이션 전용 실행 표시(`capabilities: [app-db-migrate-only]`, S15P31A406-390) 판정 단위 테스트입니다. */
class AppDbMigrateOnlyCapabilityTest {
    @Test
    fun `한 줄 목록과 여러 줄 목록의 표시를 읽는다`() {
        assertTrue(DevAppDatabaseSettings.supportsMigrateOnly("type: fullstack\ncapabilities: [app-db-migrate-only]\n"))
        assertTrue(DevAppDatabaseSettings.supportsMigrateOnly("capabilities: [\"other\", 'app-db-migrate-only'] # 주석\ndata: []\n"))
        assertTrue(
            DevAppDatabaseSettings.supportsMigrateOnly(
                "type: fullstack\ncapabilities:\n  # 앱 DB\n  - app-db-migrate-only\n  - other\nresources:\n  cpu:\n    limit: 500m\n",
            ),
        )
        assertEquals(listOf("a", "b"), DevAppDatabaseSettings.capabilities("capabilities:\n- a\n- \"b\"\ndata: []\n"))
    }

    @Test
    fun `파일이나 표시가 없거나 다른 키 아래에 있으면 지원하지 않는 것으로 본다`() {
        assertFalse(DevAppDatabaseSettings.supportsMigrateOnly(null))
        assertFalse(DevAppDatabaseSettings.supportsMigrateOnly(""))
        assertFalse(DevAppDatabaseSettings.supportsMigrateOnly("type: fullstack\ndata: []\n"))
        assertFalse(DevAppDatabaseSettings.supportsMigrateOnly("capabilities: []\n"))
        assertFalse(DevAppDatabaseSettings.supportsMigrateOnly("capabilities: app-db-migrate-only\n"), "목록이 아니면 읽지 않습니다.")
        assertFalse(DevAppDatabaseSettings.supportsMigrateOnly("resources:\n  capabilities: [app-db-migrate-only]\n"))
        assertFalse(DevAppDatabaseSettings.supportsMigrateOnly("# capabilities: [app-db-migrate-only]\ntype: fullstack\n"))
    }
}
