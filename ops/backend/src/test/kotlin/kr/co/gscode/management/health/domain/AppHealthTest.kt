package kr.co.gscode.management.health.domain

import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.app.domain.AppCategory
import kr.co.gscode.management.app.domain.AppType
import kr.co.gscode.management.member.domain.Member
import kr.co.gscode.management.template.domain.Template
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertNull

// 헬스 상태 전이(기능 명세서 9.1.4)와 장애·복구 알림 여부(9.1.5)를 검사 결과만으로 확인합니다.
class AppHealthTest {
    private val start = OffsetDateTime.parse("2026-10-20T10:00:00+09:00")

    @Nested
    inner class Starting {
        @Test
        fun `기동 중이면 기동 유예가 끝나는 시각을 주고 정상이 되면 없다`() {
            val appHealth = starting()

            assertEquals(start.plusMinutes(5), appHealth.startingUntil)
            appHealth.recordCheck(true, start.plusSeconds(30))
            assertNull(appHealth.startingUntil)
        }

        @Test
        fun `기동 중에 처음 성공하면 정상이 되고 알림은 없다`() {
            val appHealth = starting()

            assertNull(appHealth.recordCheck(true, start.plusSeconds(30)))
            assertEquals(AppHealthStatus.HEALTHY, appHealth.health)
            assertEquals(start.plusSeconds(30), appHealth.lastHealthyAt)
            assertNull(appHealth.startingSince)
        }

        @Test
        fun `기동 유예 5분 안의 실패는 장애로 보지 않는다`() {
            val appHealth = starting()

            repeat(9) { assertNull(appHealth.recordCheck(false, start.plusSeconds(30L * (it + 1)))) }
            assertEquals(AppHealthStatus.STARTING, appHealth.health)
        }

        @Test
        fun `기동 유예 5분이 지나도 성공이 없으면 장애가 되고 마지막 정상 시각 없이 알린다`() {
            val appHealth = starting()

            assertEquals(HealthAlert.Unhealthy(null), appHealth.recordCheck(false, start.plusMinutes(5)))
            assertEquals(AppHealthStatus.UNHEALTHY, appHealth.health)
        }

        @Test
        fun `작업 중에 장애가 되면 알리지 않고 작업이 끝난 뒤 첫 검사에서 한 번 알린다`() {
            val appHealth = starting()

            assertNull(appHealth.recordCheck(false, start.plusMinutes(5), notify = false))
            assertEquals(AppHealthStatus.UNHEALTHY, appHealth.health)
            assertEquals(HealthAlert.Unhealthy(null), appHealth.recordCheck(false, start.plusMinutes(6)))
            assertNull(appHealth.recordCheck(false, start.plusMinutes(7)))
        }
    }

    @Nested
    inner class Healthy {
        @Test
        fun `정상에서 연속 3회 실패하면 장애가 되고 마지막 정상 시각을 알린다`() {
            val appHealth = healthy()

            assertNull(appHealth.recordCheck(false, at(1)))
            assertNull(appHealth.recordCheck(false, at(2)))
            assertEquals(HealthAlert.Unhealthy(at(0)), appHealth.recordCheck(false, at(3)))
            assertEquals(AppHealthStatus.UNHEALTHY, appHealth.health)
            assertEquals(at(3), appHealth.changedAt)
        }

        @Test
        fun `실패 사이에 성공이 있으면 연속 실패를 다시 센다`() {
            val appHealth = healthy()

            listOf(false, false, true, false, false).forEachIndexed { index, success ->
                assertNull(appHealth.recordCheck(success, at(index + 1)))
            }
            assertEquals(AppHealthStatus.HEALTHY, appHealth.health)
            assertEquals(2, appHealth.consecutiveFailures)
        }
    }

    @Nested
    inner class Unhealthy {
        @Test
        fun `장애가 계속되어도 장애 알림은 한 번만 보낸다`() {
            val appHealth = unhealthy()

            repeat(5) { assertNull(appHealth.recordCheck(false, at(4 + it))) }
            assertEquals(AppHealthStatus.UNHEALTHY, appHealth.health)
        }

        @Test
        fun `장애 중 연속 2회 성공하면 정상이 되고 장애 시작 시각과 함께 복구를 알린다`() {
            val appHealth = unhealthy()

            assertNull(appHealth.recordCheck(true, at(4)))
            assertEquals(HealthAlert.Recovered(at(3)), appHealth.recordCheck(true, at(5)))
            assertEquals(AppHealthStatus.HEALTHY, appHealth.health)
            assertEquals(at(5), appHealth.lastHealthyAt)
        }

        @Test
        fun `장애 중 한 번 성공한 뒤 다시 실패하면 장애가 이어진다`() {
            val appHealth = unhealthy()

            assertNull(appHealth.recordCheck(true, at(4)))
            assertNull(appHealth.recordCheck(false, at(5)))
            assertNull(appHealth.recordCheck(true, at(6)))
            assertEquals(AppHealthStatus.UNHEALTHY, appHealth.health)
        }

        @Test
        fun `복구한 뒤 다시 장애가 나면 장애 알림을 다시 보낸다`() {
            val appHealth = unhealthy()
            appHealth.recordCheck(true, at(4))
            appHealth.recordCheck(true, at(5))

            appHealth.recordCheck(false, at(6))
            appHealth.recordCheck(false, at(7))
            assertEquals(HealthAlert.Unhealthy(at(5)), appHealth.recordCheck(false, at(8)))
        }
    }

    @Nested
    inner class MarkStarting {
        @Test
        fun `장애 중인 환경을 기동 중으로 되돌리면 연속 횟수를 지우고 기동 유예를 새로 센다`() {
            val appHealth = unhealthy()
            val restartedAt = at(10)

            appHealth.markStarting(restartedAt)

            assertEquals(AppHealthStatus.STARTING, appHealth.health)
            assertEquals(restartedAt, appHealth.startingSince)
            assertEquals(0, appHealth.consecutiveFailures)
            assertNull(appHealth.recordCheck(false, restartedAt.plusMinutes(4)))
        }

        @Test
        fun `기동 중으로 되돌린 뒤 유예가 지나면 장애 알림을 다시 보낸다`() {
            val appHealth = unhealthy()
            appHealth.markStarting(at(10))

            assertEquals(HealthAlert.Unhealthy(at(0)), appHealth.recordCheck(false, at(10).plusMinutes(5)))
        }
    }

    /** 첫 배포로 막 생긴 환경 */
    private fun starting() = AppHealth(app(), AppEnv.PROD, start)

    /** `at(0)`에 정상이 된 환경 */
    private fun healthy() = starting().also { it.recordCheck(true, at(0)) }

    /** `at(0)`까지 정상이다가 `at(3)`에 장애가 되어 알림을 보낸 환경 */
    private fun unhealthy() = healthy().also { appHealth -> (1..3).forEach { appHealth.recordCheck(false, at(it)) } }

    /** 30초 간격의 n번째 검사 시각 */
    private fun at(n: Int): OffsetDateTime = start.plusMinutes(1).plusSeconds(30L * n)

    private fun app() =
        App(
            "매출 대시보드",
            "sales",
            AppType.FE_BE_DB,
            AppCategory.DASHBOARD,
            Member("담당자", "sso-owner", "owner@example.com"),
            Template("fullstack", "templates/fullstack"),
        )
}
