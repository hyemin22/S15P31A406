package kr.co.gscode.deployment.datalake

import org.slf4j.LoggerFactory
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.athena.AthenaClient
import software.amazon.awssdk.services.athena.model.InvalidRequestException
import software.amazon.awssdk.services.athena.model.QueryExecutionState
import software.amazon.awssdk.services.athena.model.StatementType
import software.amazon.awssdk.services.athena.model.WorkGroupState
import java.time.Instant

/** 앱 작업 그룹에서 실행한 조회 하나입니다. [finished]가 false면(대기·실행 중) 아직 요금이 정해지지 않았습니다. */
data class AthenaQueryRun(
    val id: String,
    val submittedAt: Instant,
    val finished: Boolean,
    /** 요금이 붙는 조회(SELECT 등 DML)인지입니다. 테이블 정의(DDL)·실패한 조회는 요금이 없습니다. */
    val billed: Boolean,
    val scannedBytes: Long,
)

/** 조회 기록 한 쪽입니다. 최근 것부터이고, [nextToken]이 있으면 더 오래된 기록이 있습니다. */
data class AthenaQueryPage(
    val runs: List<AthenaQueryRun>,
    val nextToken: String?,
)

/**
 * 앱마다 하나인 Athena 작업 그룹(`gscode-app-<앱 ID>`)을 다룹니다(ADR 0043 4절).
 * 작업 그룹이 조회 결과 위치(`app-<앱 ID>/`)와 조회 1회 스캔 한도를 강제하고, 사용 중지하면 그 앱의 조회가 바로 막힙니다.
 */
interface AthenaWorkgroups {
    /** 작업 그룹을 만듭니다. 이미 있으면 설정(결과 위치·스캔 한도)만 맞추고, 켜고 끈 상태는 그대로 둡니다. */
    fun ensure(appId: Long)

    /** 작업 그룹을 지웁니다(폐기). 없으면 아무것도 하지 않습니다. */
    fun delete(appId: Long)

    /** 작업 그룹이 있는 앱입니다. */
    fun appIds(): List<Long>

    /** 켜져 있으면 true, 꺼져 있으면 false, 작업 그룹이 없으면 null입니다. */
    fun isEnabled(appId: Long): Boolean?

    fun setEnabled(
        appId: Long,
        enabled: Boolean,
    )

    /** 최근 것부터 조회 기록 한 쪽입니다. */
    fun runs(
        appId: Long,
        nextToken: String?,
    ): AthenaQueryPage

    companion object {
        const val PREFIX = "gscode-app-"

        fun name(appId: Long): String {
            require(appId > 0) { "앱 ID가 올바르지 않습니다: $appId" }
            return "$PREFIX$appId"
        }

        fun appId(name: String): Long? = name.removePrefix(PREFIX).takeIf { name.startsWith(PREFIX) }?.toLongOrNull()
    }
}

/** 운영: Athena API로 작업 그룹을 만들고 끄고 켭니다. 배포 플랫폼 역할은 `gscode-app-*` 작업 그룹만 다룰 수 있습니다. */
class AwsAthenaWorkgroups(
    private val athena: AthenaClient,
    private val resultsBucket: String,
    private val bytesPerQuery: Long,
) : AthenaWorkgroups {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun ensure(appId: Long) {
        val name = AthenaWorkgroups.name(appId)
        val output = "s3://$resultsBucket/${DataLakePolicy.resultPrefix(appId)}"
        if (isEnabled(appId) == null) {
            athena.createWorkGroup {
                it
                    .name(name)
                    .description("GSCode app $appId (ADR 0043)")
                    .configuration { c ->
                        c
                            .enforceWorkGroupConfiguration(true)
                            .publishCloudWatchMetricsEnabled(true)
                            .bytesScannedCutoffPerQuery(bytesPerQuery)
                            .resultConfiguration { r -> r.outputLocation(output) }
                    }.tags({ t -> t.key(PURPOSE_TAG).value(PURPOSE) })
            }
            log.info("앱 Athena 작업 그룹을 만들었습니다. workgroup={}", name)
            return
        }
        athena.updateWorkGroup {
            it.workGroup(name).configurationUpdates { c ->
                c
                    .enforceWorkGroupConfiguration(true)
                    .publishCloudWatchMetricsEnabled(true)
                    .bytesScannedCutoffPerQuery(bytesPerQuery)
                    .resultConfigurationUpdates { r -> r.outputLocation(output) }
            }
        }
    }

    override fun delete(appId: Long) {
        if (isEnabled(appId) == null) return
        athena.deleteWorkGroup { it.workGroup(AthenaWorkgroups.name(appId)).recursiveDeleteOption(true) }
        log.info("앱 Athena 작업 그룹을 지웠습니다. workgroup={}", AthenaWorkgroups.name(appId))
    }

    override fun appIds(): List<Long> =
        athena
            .listWorkGroupsPaginator { }
            .flatMap { it.workGroups() }
            .mapNotNull { AthenaWorkgroups.appId(it.name()) }

    override fun isEnabled(appId: Long): Boolean? =
        try {
            athena.getWorkGroup { it.workGroup(AthenaWorkgroups.name(appId)) }.workGroup().state() == WorkGroupState.ENABLED
        } catch (e: InvalidRequestException) {
            // 없는 작업 그룹은 InvalidRequestException입니다.
            null
        }

    override fun setEnabled(
        appId: Long,
        enabled: Boolean,
    ) {
        athena.updateWorkGroup {
            it.workGroup(AthenaWorkgroups.name(appId)).state(if (enabled) WorkGroupState.ENABLED else WorkGroupState.DISABLED)
        }
    }

    override fun runs(
        appId: Long,
        nextToken: String?,
    ): AthenaQueryPage {
        val page =
            athena.listQueryExecutions {
                it
                    .workGroup(AthenaWorkgroups.name(appId))
                    .maxResults(PAGE_SIZE)
                    .nextToken(nextToken)
            }
        if (page.queryExecutionIds().isEmpty()) return AthenaQueryPage(emptyList(), null)
        val runs =
            athena
                .batchGetQueryExecution { it.queryExecutionIds(page.queryExecutionIds()) }
                .queryExecutions()
                .map { run ->
                    val state = run.status().state()
                    AthenaQueryRun(
                        id = run.queryExecutionId(),
                        submittedAt = run.status().submissionDateTime(),
                        finished = state in FINISHED,
                        // 실패한 조회는 요금이 없고, 취소한 조회는 읽은 만큼 냅니다.
                        billed = run.statementType() == StatementType.DML && state != QueryExecutionState.FAILED,
                        scannedBytes = run.statistics()?.dataScannedInBytes() ?: 0,
                    )
                }.sortedByDescending { it.submittedAt }
        return AthenaQueryPage(runs, page.nextToken())
    }

    companion object {
        const val PURPOSE_TAG = "gscode:purpose"
        const val PURPOSE = "app-data"
        private const val PAGE_SIZE = 50
        private val FINISHED = setOf(QueryExecutionState.SUCCEEDED, QueryExecutionState.FAILED, QueryExecutionState.CANCELLED)

        fun createClient(region: String): AthenaClient =
            AthenaClient
                .builder()
                .region(Region.of(region))
                .credentialsProvider(DefaultCredentialsProvider.builder().build())
                .build()
    }
}
