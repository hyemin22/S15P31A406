package kr.co.gscode.deployment.deploy

import kr.co.gscode.deployment.deploy.dto.PipelineResponse
import kr.co.gscode.deployment.deploy.service.DevAppDatabaseDeployer
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.jenkins.PipelineStatus
import kr.co.gscode.deployment.jenkins.StageStatus
import kr.co.gscode.deployment.manifest.DevDeployStage
import kr.co.gscode.deployment.project.domain.DevelopDeployDbStep
import kr.co.gscode.deployment.project.domain.DevelopDeployStatus
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** DEP-06의 테스트 DB 단계(ADR 0035 6·14절)와 마이그레이션 경고 문구 단위 테스트입니다. */
class PipelineDatabaseStageTest {
    private val built =
        PipelineResponse(
            deploymentId = "3-a",
            projectId = 3,
            status = PipelineStatus.SUCCEEDED,
            gitRef = "main",
            commitSha = null,
            buildNumber = 1,
            startedAt = null,
            durationMs = null,
            failedStage = null,
            stages = listOf("Verify", "Build", "Test", "Push Image").map { PipelineResponse.StageResponse(it, StageStatus.SUCCESS, 1) },
        )

    @Test
    fun `release를 커밋하기 전이면 진행 중이고 개발 배포 단계는 아직 실행하지 않았다`() {
        val response = built.withDatabase(DevelopDeployDbStep.CREATE_DATABASE, DevelopDeployStatus.DEPLOYING, null)

        assertEquals(PipelineStatus.IN_PROGRESS, response.status)
        assertEquals(listOf("VERIFY", "BUILD", "TEST", "PUSH_IMAGE", "APP_DATABASE", "DEPLOY_DEV"), response.stages.map { it.key })
        assertEquals(StageStatus.IN_PROGRESS, response.stages[4].status)
        assertEquals(StageStatus.NOT_RUN, response.stages[5].status)
        assertEquals("테스트 DB 만들기", response.database?.label)
    }

    @Test
    fun `release 커밋 전 단계에서 실패하면 테스트 DB 단계 실패이고 플랫폼 쪽 실패다`() {
        val response = built.withPlatformFailure().withDatabase(DevelopDeployDbStep.PREPARE_APP, DevelopDeployStatus.FAILED, null)

        assertEquals(PipelineStatus.FAILED, response.status)
        assertEquals(PipelineResponse.DATABASE_STAGE, response.failedStage)
        assertTrue(response.platformFailure)
        assertFalse(response.stages.any { it.name == PipelineResponse.PLATFORM_STAGE })
        assertEquals(StageStatus.FAILURE, response.database?.status)
    }

    @Test
    fun `마이그레이션이 실패하면 테스트 DB 단계와 개발 배포 단계가 실패이고, 기동만 실패하면 테스트 DB 단계는 성공이다`() {
        val failed = built.withDevDeployStage(DevDeployStage.FAILED)

        val migration = failed.withDatabase(DevelopDeployDbStep.MIGRATE, DevelopDeployStatus.FAILED, null)
        assertEquals(StageStatus.FAILURE, migration.database?.status)
        assertEquals(PipelineResponse.DEV_DEPLOY_STAGE, migration.failedStage)
        assertFalse(migration.platformFailure)

        val activate = failed.withDatabase(DevelopDeployDbStep.ACTIVATE, DevelopDeployStatus.FAILED, 5_000)
        assertEquals(StageStatus.SUCCESS, activate.database?.status)
        assertEquals(StageStatus.FAILURE, activate.stages.single { it.name == PipelineResponse.DEV_DEPLOY_STAGE }.status)
    }

    @Test
    fun `마이그레이션이 30초를 넘으면 걸린 시간과 쓰기 잠금 경고를 보여 준다`() {
        assertNull(PipelineResponse.migrationWarning(null))
        assertNull(PipelineResponse.migrationWarning(30_000))
        assertEquals(
            "마이그레이션이 테스트 DB에서 31초 걸렸습니다. 공개 승인 때 그동안 공개 앱의 저장이 막힙니다.",
            PipelineResponse.migrationWarning(30_001),
        )
        val response =
            built
                .withDevDeployStage(
                    DevDeployStage.SUCCEEDED,
                ).withDatabase(DevelopDeployDbStep.ACTIVATE, DevelopDeployStatus.SUCCEEDED, 61_000)
        assertEquals(StageStatus.SUCCESS, response.database?.status)
        assertEquals(61_000, response.database?.migrationDurationMs)
        assertTrue(checkNotNull(response.database?.migrationWarning).contains("61초"))
    }

    @Test
    fun `앱 DB 공간 부족은 그 문구를 실패 사유로 쓰고, 나머지는 단계별 문구다`() {
        val spaceExhausted =
            DevAppDatabaseDeployer.messageOf(DevelopDeployDbStep.CREATE_DATABASE, BusinessException(ErrorCode.APP_DB_SPACE_EXHAUSTED))
        assertTrue(spaceExhausted.contains("ERR-ADB-01"))
        assertEquals(
            DevAppDatabaseDeployer.MESSAGE_CREATE_FAILED,
            DevAppDatabaseDeployer.messageOf(DevelopDeployDbStep.CREATE_DATABASE, IllegalStateException()),
        )
        assertEquals(
            DevAppDatabaseDeployer.MESSAGE_PREPARE_FAILED,
            DevAppDatabaseDeployer.messageOf(DevelopDeployDbStep.PREPARE_APP, RuntimeException()),
        )
    }
}
