package kr.co.gscode.management.lifecycle

import kr.co.gscode.management.OpsIntegrationTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Transactional
class LifecycleSafetyIntegrationTests : OpsIntegrationTest() {
    @Autowired lateinit var jdbc: JdbcTemplate

    @BeforeEach
    fun reset() {
        jdbc.execute("TRUNCATE access_collection_sample")
    }

    private fun gaps(at: String) =
        jdbc.queryForList("SELECT gap_date FROM ops_access_collection_gaps(?::timestamptz)", LocalDate::class.java, at)

    @Test
    fun `접속이 없어도 출시 후 점검이 정상이면 공백이 없고 출시 전 날짜는 제외한다`() {
        jdbc.execute(
            "INSERT INTO access_collection_sample SELECT x,true FROM generate_series('2026-11-03 12:00+09'::timestamptz,'2026-11-04 00:30+09',interval '1 minute') x",
        )
        assertEquals(emptyList(), gaps("2026-11-04 00:30+09"))
        jdbc.execute("UPDATE access_collection_sample SET healthy=false WHERE checked_at='2026-11-03 13:00+09'")
        assertEquals(listOf(LocalDate.parse("2026-11-03")), gaps("2026-11-04 00:30+09"))
    }

    @Test
    fun `수집 점검 누락과 초기 미확인은 접속량 없이도 자동 정리를 막는다`() {
        assertEquals(listOf(LocalDate.parse("2026-11-04")), gaps("2026-11-04 00:30+09"))
        jdbc.execute("INSERT INTO access_collection_sample VALUES ('2026-11-03 23:55+09',true),('2026-11-04 00:20+09',true)")
        assertEquals(listOf(LocalDate.parse("2026-11-04")), gaps("2026-11-04 00:25+09"))
    }

    @Test
    fun `판정 범위 앞에서 시작해 범위 안까지 이어진 공백도 공백이다`() {
        // 9월 30일까지 수집하다 멈추고 10월 26일에 다시 수집했다. 판정 범위(11월 5일 기준 32일)에는 10월 26일 뒤 기록만 있다.
        jdbc.execute("INSERT INTO access_collection_sample VALUES ('2026-09-30 23:59+09',true)")
        jdbc.execute(
            "INSERT INTO access_collection_sample SELECT x,true FROM generate_series('2026-10-26 00:00+09'::timestamptz,'2026-11-05 00:30+09',interval '1 minute') x",
        )
        val expected =
            generateSequence(
                LocalDate.parse("2026-10-06"),
            ) { it.plusDays(1) }.takeWhile { it <= LocalDate.parse("2026-10-26") }.toList()
        assertEquals(expected, gaps("2026-11-05 00:30+09"))
    }

    @Test
    fun `판정 범위 안에 점검이 없으면 범위 전체가 공백이다`() {
        jdbc.execute("INSERT INTO access_collection_sample VALUES ('2026-09-01 00:00+09',true)")
        assertEquals(31, gaps("2026-11-05 00:30+09").size)
    }

    @Test
    fun `예고 당일 접속과 예고 뒤 시작한 심사는 과거 예고를 무효로 한다`() {
        val owner =
            jdbc.queryForObject(
                "INSERT INTO member(name,sso_subject,email,role) VALUES ('audit','audit-unique','audit@example.invalid','DEVELOPER') RETURNING member_id",
                Long::class.java,
            )!!
        val template =
            jdbc.queryForObject(
                "INSERT INTO template(name,repo_url) VALUES ('audit-template','templates/audit') RETURNING template_id",
                Long::class.java,
            )!!
        val app =
            jdbc.queryForObject(
                "INSERT INTO app(name,domain,type,category,status,owner_id,template_id,last_accessed_at,created_at) VALUES ('audit-app','audit-app','FE_BE','ETC','OPERATING',?,?,'2026-10-01 12:00+09','2026-09-01 00:00+09') RETURNING app_id",
                Long::class.java,
                owner,
                template,
            )!!
        jdbc.update(
            "INSERT INTO lifecycle_event(app_id,event_type,created_at,respond_until) VALUES (?,'OWNER_NOTIFIED','2026-10-01 00:30+09','2026-10-08')",
            app,
        )
        assertFalse(target(app, "2026-10-31"))
        jdbc.update("UPDATE app SET last_accessed_at='2026-09-01 00:00+09' WHERE app_id=?", app)
        assertTrue(target(app, "2026-10-31"))
        jdbc.update(
            "INSERT INTO publish_request(app_id,requester_id,image_name,change_log,status,created_at,closed_at) VALUES (?,?,'image','test','CANCELED','2026-10-02 00:00+09','2026-10-04 00:00+09')",
            app,
            owner,
        )
        assertFalse(target(app, "2026-10-31"))
        jdbc.update(
            "INSERT INTO lifecycle_event(app_id,event_type,created_at,respond_until) VALUES (?,'OWNER_NOTIFIED','2026-10-31 00:30+09','2026-11-07')",
            app,
        )
        assertFalse(target(app, "2026-11-06"))
        assertTrue(target(app, "2026-11-07"))
    }

    private fun target(
        app: Long,
        day: String,
    ) = jdbc.queryForObject("SELECT auto_stop_target FROM ops_app_lifecycle(?::date) WHERE app_id=?", Boolean::class.java, day, app) == true
}
