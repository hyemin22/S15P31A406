package kr.co.gscode.management.lifecycle.domain

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.management.app.domain.AppStatus
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LifecycleStateTest {
    @Nested
    inner class StageOf {
        @Test
        fun `가동 상태는 비활성 여부로 ACTIVE와 INACTIVE로 나뉜다`() {
            assertEquals(Stage.ACTIVE, state(AppStatus.OPERATING).stage)
            assertEquals(Stage.INACTIVE, state(AppStatus.DEVELOPING, inactive = true).stage)
        }

        @Test
        fun `중단·삭제는 상태 이름과 같은 단계이고, 이전 보관은 중단 단계다`() {
            assertEquals(Stage.STOPPED, state(AppStatus.STOPPED).stage)
            assertEquals(Stage.STOPPED, state(AppStatus.ARCHIVED).stage)
            assertEquals(Stage.DISPOSED, state(AppStatus.DISPOSED).stage)
        }
    }

    @Nested
    inner class DaysLeft {
        @Test
        fun `다음 단계 예정일까지 남은 일수를 센다`() {
            val state = state(AppStatus.STOPPED, nextStageOn = LocalDate.of(2026, 11, 18))

            assertEquals(29, state.daysLeft(LocalDate.of(2026, 10, 20)))
        }

        @Test
        fun `다음 단계 예정일이 없으면 null이다`() {
            assertNull(state(AppStatus.OPERATING).daysLeft(LocalDate.of(2026, 10, 20)))
        }
    }

    @Nested
    inner class AllowedActions {
        private val admin = setOf(PlatformRole.ADMIN)
        private val today = LocalDate.of(2026, 10, 20)

        @Test
        fun `가동 상태의 관리자는 중지·연장·담당 변경을 할 수 있다`() {
            assertEquals(
                listOf(AppAction.STOP, AppAction.EXTEND, AppAction.CHANGE_OWNER),
                state(AppStatus.OPERATING).allowedActions(admin, today),
            )
        }

        @Test
        fun `중단된 앱은 재시작·삭제를, 2단계 전에 보관된 앱은 삭제만 할 수 있다`() {
            assertEquals(
                listOf(AppAction.RESTART, AppAction.DELETE, AppAction.CHANGE_OWNER),
                state(AppStatus.STOPPED).allowedActions(admin, today),
            )
            assertEquals(listOf(AppAction.DELETE), state(AppStatus.ARCHIVED).allowedActions(admin, today))
        }

        @Test
        fun `비활성 앱은 복구할 수 있으면 백업 삭제일 전날까지 복구할 수 있다`() {
            val restorable = { on: LocalDate -> state(AppStatus.DISPOSED, nextStageOn = on, restorable = true) }

            assertEquals(listOf(AppAction.RESTORE), restorable(today.plusDays(1)).allowedActions(admin, today))
            assertEquals(emptyList(), restorable(today).allowedActions(admin, today))
            // 배포 플랫폼에서 지웠거나 최종 정리한 앱
            assertEquals(emptyList(), state(AppStatus.DISPOSED, nextStageOn = today.plusDays(1)).allowedActions(admin, today))
        }

        @Test
        fun `진행 중인 작업이 있으면 관리자도 동작할 수 없다`() {
            val running =
                state(
                    AppStatus.OPERATING,
                    currentOperation = LifecycleState.CurrentOperation(Operation.STOP, OffsetDateTime.now(), 1),
                )

            assertEquals(emptyList(), running.allowedActions(admin, today))
        }

        @Test
        fun `승인자는 읽기만 하므로 동작이 없다`() {
            assertEquals(emptyList(), state(AppStatus.OPERATING).allowedActions(setOf(PlatformRole.REVIEWER), today))
        }
    }

    private fun state(
        status: AppStatus,
        inactive: Boolean = false,
        nextStageOn: LocalDate? = null,
        currentOperation: LifecycleState.CurrentOperation? = null,
        restorable: Boolean = false,
    ) = LifecycleState(
        appId = 1,
        status = status,
        reviewing = false,
        inactive = inactive,
        detectedOn = null,
        notifiedOn = null,
        respondUntil = null,
        adminNotified = false,
        autoStopTarget = false,
        autoStopHalted = false,
        enteredOn = null,
        nextStageOn = nextStageOn,
        currentOperation = currentOperation,
        lastOperation = null,
        latestBackup = null,
        backupTarget = BackupTarget.NONE,
        disposeNoticeDue = false,
        restorable = restorable,
    )
}
