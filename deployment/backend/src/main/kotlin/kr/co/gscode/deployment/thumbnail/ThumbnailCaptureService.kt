package kr.co.gscode.deployment.thumbnail

import jakarta.annotation.PreDestroy
import kr.co.gscode.common.auth.ThumbnailCaptureJwt
import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.global.config.ServiceAddressProperties
import kr.co.gscode.deployment.jenkins.JenkinsClient
import kr.co.gscode.deployment.jenkins.ThumbnailCaptureTrigger
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.DevDeployStage
import kr.co.gscode.deployment.project.repository.AppRepository
import org.slf4j.LoggerFactory
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** 촬영 요청 한 건의 확인 결과입니다. */
enum class CaptureOutcome {
    /** Jenkins 촬영 Job을 실행했습니다. */
    TRIGGERED,

    /** 아직 Argo CD가 반영하지 않았거나 Jenkins를 부르지 못했습니다. 시간 안이면 다시 확인합니다. */
    WAITING,

    /** 찍지 않습니다(직접 올린 썸네일 있음, 더 새 배포가 있음, 배포 실패, 배포 정의 저장소 꺼짐, 앱 없음, 시간 초과). */
    SKIPPED,
}

/**
 * 확인용 배포가 끝난 앱의 첫 화면을 Jenkins 촬영 Job(Playwright)에 찍게 합니다(S15P31A406-261, ADR 0029).
 *
 * 1. Jenkins 웹훅(HOOK-01)이 개발 배포를 커밋하면 [requestAfterCommit]이 이 배포를 기억합니다.
 * 2. [ThumbnailCaptureProperties.pollInterval]마다 DEP-06과 같은 판정([DeployManifestService.devDeployStage])으로 Argo CD 반영을 확인합니다.
 * 3. 반영되면 그 앱의 확인용 호스트에서만 10분 쓸 수 있는 촬영 토큰을 만들어 촬영 Job을 실행합니다. Job이 이미지를 HOOK-03으로 올립니다.
 *
 * 담당 현업자·관리자가 직접 올린 썸네일이 있으면 찍지 않습니다. 기다리는 배포는 이 pod의 메모리에만 있어 재시작하면 잊고, 다음 확인용 배포에서 다시 찍습니다.
 * 촬영은 앱 빌드 결과·DEP-06에 영향을 주지 않습니다.
 */
@Service
class ThumbnailCaptureService(
    private val appRepository: AppRepository,
    private val deployManifestService: DeployManifestService,
    private val jenkinsClient: JenkinsClient,
    private val addresses: ServiceAddressProperties,
    private val properties: ThumbnailCaptureProperties,
    transactionManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val clock: Clock = Clock.systemUTC()
    private val reads = TransactionTemplate(transactionManager).apply { isReadOnly = true }
    private val scheduler: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { Thread(it, "thumbnail-capture").apply { isDaemon = true } }

    /** 웹훅 트랜잭션이 커밋된 뒤에만 기다리기 시작합니다. 되돌린 배포는 찍지 않습니다. */
    fun requestAfterCommit(
        projectId: Long,
        deploymentId: DeploymentId,
        imageName: String,
    ) {
        if (!properties.isEnabled) return
        val deadline = clock.instant().plus(properties.timeout)
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCommit() = schedule(projectId, deploymentId, imageName, deadline)
            },
        )
    }

    /**
     * 기다리는 배포를 한 번 확인합니다. 반영됐으면 촬영 Job을 실행하고, 아직이면 [WAITING]입니다.
     * 테스트는 이 함수를 직접 부릅니다.
     */
    fun process(
        projectId: Long,
        deploymentId: DeploymentId,
        imageName: String,
        deadline: Instant,
    ): CaptureOutcome {
        val target = reads.execute { readyTarget(projectId, deploymentId, imageName) } ?: return CaptureOutcome.SKIPPED
        if (target == WAIT) return if (clock.instant().isAfter(deadline)) skip(deploymentId, "반영 시간 초과") else CaptureOutcome.WAITING
        val host = URI(target).host
        return try {
            jenkinsClient.triggerThumbnailCapture(
                properties.job,
                ThumbnailCaptureTrigger(projectId, deploymentId.value, target, ThumbnailCaptureJwt.issue(properties.key, projectId, host)),
            )
            log.info("썸네일 촬영을 요청했습니다. projectId={} requestId={}", projectId, deploymentId.value)
            CaptureOutcome.TRIGGERED
        } catch (e: RuntimeException) {
            log.warn("썸네일 촬영 Job을 실행하지 못했습니다. 다시 시도합니다. projectId={} requestId={}", projectId, deploymentId.value, e)
            if (clock.instant().isAfter(deadline)) CaptureOutcome.SKIPPED else CaptureOutcome.WAITING
        }
    }

    /** 찍을 확인용 주소를 돌려줍니다. 아직이면 [WAIT], 찍지 않으면 null입니다. */
    private fun readyTarget(
        projectId: Long,
        deploymentId: DeploymentId,
        imageName: String,
    ): String? {
        val app = appRepository.findByIdOrNull(projectId)?.takeUnless { it.isDisposed } ?: return null
        if (app.developImageName != imageName) return null.also { skip(deploymentId, "더 새 확인용 배포가 있음") }
        if (ThumbnailKey.parse(app.thumbnailKey)?.source == ThumbnailSource.MANUAL) {
            return null.also { skip(deploymentId, "직접 올린 썸네일이 있음") }
        }
        return when (deployManifestService.devDeployStage(app, deploymentId)) {
            DevDeployStage.SUCCEEDED -> addresses.devServiceUrl(app.domain) + "/"
            DevDeployStage.IN_PROGRESS -> WAIT
            null -> null.also { skip(deploymentId, "배포 정의 저장소·Argo CD 설정 없음") }
            else -> null.also { skip(deploymentId, "확인용 배포 실패") }
        }
    }

    private fun schedule(
        projectId: Long,
        deploymentId: DeploymentId,
        imageName: String,
        deadline: Instant,
    ) {
        scheduler.schedule(
            {
                val outcome =
                    try {
                        process(projectId, deploymentId, imageName, deadline)
                    } catch (e: RuntimeException) {
                        log.warn("썸네일 촬영 준비를 확인하지 못했습니다. requestId={}", deploymentId.value, e)
                        if (clock.instant().isAfter(deadline)) CaptureOutcome.SKIPPED else CaptureOutcome.WAITING
                    }
                if (outcome == CaptureOutcome.WAITING) schedule(projectId, deploymentId, imageName, deadline)
            },
            properties.pollInterval.toMillis(),
            TimeUnit.MILLISECONDS,
        )
    }

    private fun skip(
        deploymentId: DeploymentId,
        reason: String,
    ): CaptureOutcome {
        log.info("썸네일을 자동으로 찍지 않습니다({}). requestId={}", reason, deploymentId.value)
        return CaptureOutcome.SKIPPED
    }

    @PreDestroy
    fun shutdown() {
        scheduler.shutdownNow()
    }

    private companion object {
        const val WAIT = "__wait__"
    }
}
