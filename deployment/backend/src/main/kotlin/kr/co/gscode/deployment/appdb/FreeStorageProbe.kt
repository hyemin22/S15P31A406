package kr.co.gscode.deployment.appdb

import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient
import software.amazon.awssdk.services.cloudwatch.model.Dimension
import software.amazon.awssdk.services.cloudwatch.model.Statistic
import java.time.Clock
import java.time.Duration

/** RDS의 실제 남은 저장공간을 읽습니다(ADR 0035 13절 「실제 남은 공간」). */
fun interface FreeStorageProbe {
    /** 남은 공간(바이트)입니다. 잴 수 없는 환경(로컬)이면 null이고, 그때는 이 조건을 보지 않습니다. 읽다가 실패하면 예외를 던집니다. */
    fun freeBytes(): Long?

    companion object {
        /** 로컬 E2E: CloudWatch가 없어 예약 개수(조건 1)만 봅니다. */
        val NOT_MEASURED = FreeStorageProbe { null }
    }
}

/**
 * CloudWatch `AWS/RDS` `FreeStorageSpace`의 최근 5분 최솟값을 읽습니다(`cloudwatch:GetMetricStatistics`, 무료 요청 범위).
 * 값이 없으면(지표가 늦음) 예외를 던져 새 DB를 만들지 않습니다.
 */
class CloudWatchFreeStorageProbe(
    private val client: CloudWatchClient,
    private val instanceId: String,
    private val clock: Clock = Clock.systemUTC(),
) : FreeStorageProbe {
    override fun freeBytes(): Long {
        val end = clock.instant()
        val response =
            client.getMetricStatistics {
                it
                    .namespace("AWS/RDS")
                    .metricName("FreeStorageSpace")
                    .dimensions(
                        Dimension
                            .builder()
                            .name("DBInstanceIdentifier")
                            .value(instanceId)
                            .build(),
                    ).startTime(end.minus(WINDOW))
                    .endTime(end)
                    .period(PERIOD_SECONDS)
                    .statistics(Statistic.MINIMUM)
            }
        val minimum = response.datapoints().mapNotNull { it.minimum() }.minOrNull()
        checkNotNull(minimum) { "최근 5분 FreeStorageSpace 값이 없습니다." }
        return minimum.toLong()
    }

    companion object {
        private val WINDOW: Duration = Duration.ofMinutes(5)
        private const val PERIOD_SECONDS = 60

        fun createClient(region: String): CloudWatchClient =
            CloudWatchClient
                .builder()
                .region(Region.of(region))
                .credentialsProvider(DefaultCredentialsProvider.builder().build())
                .build()
    }
}
