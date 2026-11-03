package kr.co.gscode.deployment.releasetag

import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.ConnectionCallback
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.event.TransactionalEventListener
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 공개 승인한 산출물에 ECR `release-` 태그를 붙이는 설정입니다(S15P31A406-445).
 * ECR이 아닌 산출물(로컬 Harbor 등)은 켜져 있어도 건너뛰므로 기본은 켜 둡니다.
 */
@ConfigurationProperties("gscode.release-image-tag")
data class ReleaseImageTagProperties(
    /** 끄면 승인 때 태그를 붙이지 않고 재시도도 하지 않습니다. 소급 적용(CLI)은 이 값과 상관없습니다. */
    val enabled: Boolean = true,
    /** 붙이지 못한 태그를 다시 붙여 보는 간격입니다. 0이면 다시 하지 않습니다. */
    val retryInterval: Duration = Duration.ofHours(1),
    /** 다시 붙여 볼 범위: 이 기간 안에 심사를 마친 승인 요청입니다. 그보다 오래된 요청은 소급 적용으로 붙입니다. */
    val retryWindow: Duration = Duration.ofDays(7),
)

/** 공개 승인이 커밋되면 [ReleaseImageTagService]가 그 요청의 산출물에 태그를 붙입니다. */
data class ReleaseApproved(
    val publishRequestId: Long,
    val imageName: String,
)

/**
 * 공개 승인(APR-03)으로 공개된 산출물에 `release-{공개 요청 ID}` 태그를 붙입니다([ADR 0014](docs/wiki/02-architecture/adr/0014-gitops-deploy-repo-argocd.md) 흐름 5).
 * 앱 DB 전환 없는 승인([kr.co.gscode.deployment.approval.service.ApprovalService.decide])과 앱 DB 공개 승인 전환의 완료
 * ([kr.co.gscode.deployment.approval.service.AppDatabasePromoter.switchRoute])가 [ReleaseApproved]를 내고, 커밋된 뒤 별도 스레드에서 붙입니다.
 * 같은 산출물을 다시 승인한 요청(S15P31A406-423)도 새 요청 ID로 태그를 하나 더 붙입니다.
 *
 * 태그를 붙이지 못해도 승인은 그대로입니다. 로그를 남기고, [ReleaseImageTagProperties.retryInterval]마다 최근
 * ([ReleaseImageTagProperties.retryWindow]) 승인 요청을 모두 다시 확인해 빠진 태그를 붙입니다. 이미 붙어 있으면 아무것도 하지 않습니다.
 * 배포 플랫폼이 다시 떠 붙이지 못한 작업도 이 재시도가 붙입니다. 더 오래된 요청은 소급 적용([main])으로 붙입니다.
 */
@Service
class ReleaseImageTagService(
    private val properties: ReleaseImageTagProperties,
    private val jdbcTemplate: JdbcTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val executor: ExecutorService =
        Executors.newSingleThreadExecutor { Thread(it, "release-image-tag").apply { isDaemon = true } }
    private val scheduler: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { Thread(it, "release-image-tag-retry").apply { isDaemon = true } }

    /** 태그를 붙이는 쪽과 작업 스레드입니다. 테스트가 바꿉니다. */
    var tagger: ReleaseImageTagger = EcrReleaseImageTagger()
    var dispatch: (Runnable) -> Unit = { executor.execute(it) }
    var clock: Clock = Clock.systemUTC()

    @TransactionalEventListener(fallbackExecution = true)
    fun onApproved(event: ReleaseApproved) {
        if (!properties.enabled) return
        dispatch { tagQuietly(event.publishRequestId, event.imageName) }
    }

    /** 최근 승인 요청의 빠진 태그를 붙입니다. 붙인 수와 실패 수를 돌려줍니다. 테스트가 직접 부릅니다. */
    fun retry(): RetryResult {
        if (!properties.enabled) return RetryResult(0, 0)
        val since = OffsetDateTime.now(clock).minus(properties.retryWindow)
        val releases = jdbcTemplate.execute(ConnectionCallback { ApprovedReleases.read(it, since) }).orEmpty()
        var tagged = 0
        var failed = 0
        releases.forEach {
            when (tagQuietly(it.publishRequestId, it.imageName)) {
                ReleaseTagOutcome.TAGGED -> tagged++
                null -> failed++
                else -> Unit
            }
        }
        if (tagged > 0 || failed > 0) log.info("공개 승인 이미지 태그를 다시 확인했습니다. checked={} tagged={} failed={}", releases.size, tagged, failed)
        return RetryResult(tagged, failed)
    }

    /** 태그를 붙이고 결과를 남깁니다. 실패하면 null이고, 다음 재시도에서 다시 붙입니다. */
    private fun tagQuietly(
        publishRequestId: Long,
        imageName: String,
    ): ReleaseTagOutcome? =
        try {
            tagger.tag(publishRequestId, imageName, apply = true).also { outcome ->
                when (outcome) {
                    ReleaseTagOutcome.TAGGED ->
                        log.info(
                            "공개 승인 이미지에 태그를 붙였습니다. publishRequestId={} tag={}",
                            publishRequestId,
                            EcrReleaseImageTagger.tagOf(publishRequestId),
                        )
                    ReleaseTagOutcome.IMAGE_NOT_FOUND ->
                        log.warn(
                            "공개 승인 이미지가 ECR에 없어 태그를 붙이지 못했습니다. 이 버전으로는 롤백할 수 없습니다. publishRequestId={} image={}",
                            publishRequestId,
                            imageName,
                        )
                    else -> Unit
                }
            }
        } catch (e: Exception) {
            log.warn("공개 승인 이미지에 태그를 붙이지 못했습니다. 다음 재시도에서 다시 붙입니다. publishRequestId={} image={}", publishRequestId, imageName, e)
            null
        }

    @EventListener(ApplicationReadyEvent::class)
    fun start() {
        val interval = properties.retryInterval
        if (!properties.enabled || interval.isZero || interval.isNegative) return
        scheduler.scheduleWithFixedDelay(
            { runCatching { retry() }.onFailure { log.warn("공개 승인 이미지 태그를 다시 확인하지 못했습니다.", it) } },
            minOf(interval, FIRST_RETRY_DELAY).toSeconds(),
            interval.toSeconds(),
            TimeUnit.SECONDS,
        )
    }

    @PreDestroy
    fun shutdown() {
        scheduler.shutdownNow()
        executor.shutdownNow()
    }

    data class RetryResult(
        val tagged: Int,
        val failed: Int,
    )

    private companion object {
        /** 다시 뜬 뒤 첫 확인까지 기다리는 시간입니다. 직전에 붙이지 못한 태그를 오래 두지 않습니다. */
        val FIRST_RETRY_DELAY: Duration = Duration.ofMinutes(5)
    }
}
