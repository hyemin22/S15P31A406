package kr.co.gscode.management.lifecycle

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kr.co.gscode.management.app.FakeDeploymentPlatform
import kr.co.gscode.management.app.client.DeploymentInfoProperties
import kr.co.gscode.management.lifecycle.client.HttpDeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.service.StepResult
import kr.co.gscode.management.lifecycle.service.callStep
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import ch.qos.logback.classic.Logger as LogbackLogger

/** 중단 절차의 실행 정지 확인(QUIESCE)이 배포 플랫폼의 대기 응답과 실패 응답을 로그에서 구분하는지 확인합니다. */
class OperationStepLogTest {
    private val client = HttpDeploymentRuntimeClient(DeploymentInfoProperties(FakeDeploymentPlatform.url, "secret-token"))
    private val log = LoggerFactory.getLogger("test.OperationStepLog") as LogbackLogger
    private val events = ListAppender<ILoggingEvent>()
    private val operation = RunningOperation(27, Operation.STOP, 3, null, null, OffsetDateTime.parse("2026-11-04T10:00:00+09:00"))

    @BeforeEach
    fun setUp() {
        FakeDeploymentPlatform.reset()
        events.start()
        log.addAppender(events)
    }

    @AfterEach
    fun tearDown() {
        log.detachAppender(events)
        FakeDeploymentPlatform.reset()
    }

    @Test
    fun `실행 정지 반영을 기다린다는 409 응답은 스택 없는 WARN 한 줄로 남기고 다시 시도한다`() {
        FakeDeploymentPlatform.respondRuntimeBodyStatus = { 409 }
        FakeDeploymentPlatform.respondRuntimeBody = {
            """{"error":{"code":"ERR-SVC-05","message":"앞 단계가 아직 반영되지 않았습니다. 잠시 뒤 다시 시도해 주세요.",""" +
                """"fields":[{"field":"state","reason":"실행 정지가 아직 반영되지 않았습니다"}]}}"""
        }

        assertEquals(StepResult.Retry("실행 정지 반영과 쓰기 차단을 기다립니다"), quiesce())

        val event = events.list.single()
        assertEquals(Level.WARN, event.level)
        assertNull(event.throwableProxy)
        assertTrue(event.formattedMessage.contains("appId=27") && event.formattedMessage.contains("reason=실행 정지가 아직 반영되지 않았습니다"))
    }

    @Test
    fun `서버 오류 응답은 지금처럼 스택과 함께 ERROR로 남기고 다시 시도한다`() {
        FakeDeploymentPlatform.respondRuntime = { 500 }

        assertEquals(StepResult.Retry("실행 정지 반영과 쓰기 차단을 기다립니다"), quiesce())

        val event = events.list.single()
        assertEquals(Level.ERROR, event.level)
        assertNotNull(event.throwableProxy)
        assertTrue(event.formattedMessage.contains("appId=27"))
    }

    @Test
    fun `늦게 도착한 이전 작업이라는 409 ERR-SVC-01은 대기가 아니므로 ERROR로 남긴다`() {
        FakeDeploymentPlatform.respondRuntimeBodyStatus = { 409 }
        FakeDeploymentPlatform.respondRuntimeBody = { """{"error":{"code":"ERR-SVC-01","message":"운영 관리 작업이 진행 중입니다."}}""" }

        assertEquals(StepResult.Retry("실행 정지 반영과 쓰기 차단을 기다립니다"), quiesce())

        assertEquals(Level.ERROR, events.list.single().level)
    }

    /** StopProcedure의 QUIESCE 단계와 같은 호출입니다. */
    private fun quiesce(): StepResult =
        log.callStep(operation, "실행 정지 반영과 쓰기 차단을 기다립니다", { StepResult.Retry(it) }) {
            client.quiesceApp(operation.appId, operation.startedEventId)
        }
}
