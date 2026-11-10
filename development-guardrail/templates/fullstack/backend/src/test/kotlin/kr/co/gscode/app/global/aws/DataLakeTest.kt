package kr.co.gscode.app.global.aws

import kr.co.gscode.app.Application
import org.junit.jupiter.api.Test
import org.springframework.boot.SpringApplication
import software.amazon.awssdk.services.athena.AthenaClient
import software.amazon.awssdk.services.athena.model.ColumnInfo
import software.amazon.awssdk.services.athena.model.Datum
import software.amazon.awssdk.services.athena.model.GetQueryExecutionRequest
import software.amazon.awssdk.services.athena.model.GetQueryExecutionResponse
import software.amazon.awssdk.services.athena.model.GetQueryResultsRequest
import software.amazon.awssdk.services.athena.model.GetQueryResultsResponse
import software.amazon.awssdk.services.athena.model.InvalidRequestException
import software.amazon.awssdk.services.athena.model.QueryExecutionState
import software.amazon.awssdk.services.athena.model.Row
import software.amazon.awssdk.services.athena.model.StartQueryExecutionRequest
import software.amazon.awssdk.services.athena.model.StartQueryExecutionResponse
import software.amazon.awssdk.services.athena.model.StopQueryExecutionRequest
import software.amazon.awssdk.services.athena.model.StopQueryExecutionResponse
import software.amazon.awssdk.services.s3.S3Client
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Athena·오브젝트 스토리지 연결(ADR 0043)은 값이 있는 공개 pod에서만 쓰고, 같은 SQL은 캐시해 조회 요금을 줄입니다. AWS는 가짜입니다. */
class DataLakeTest {
    private val settings = DataLake.Settings("us-east-2", "gscode-app-12", "gscode_data", "s3://gscode-athena-results-1/app-12/")

    @Test
    fun `값이 없으면 쓸 수 없다고 알리고 앱은 그대로 뜬다`() {
        SpringApplication.run(Application::class.java, "--server.port=0").use { context ->
            val dataLake = context.getBean(DataLake::class.java)
            assertFalse(dataLake.isAvailable)
            assertFailsWith<DataLakeUnavailableException> { dataLake.query("SELECT 1") }
            assertFailsWith<DataLakeUnavailableException> { dataLake.s3() }
        }
    }

    @Test
    fun `작업 그룹·DB·자기 결과 경로로 조회하고 열 이름 줄을 뺀 결과를 주며, 같은 SQL은 캐시 시간 동안 다시 조회하지 않는다`() {
        val athena = FakeAthena(states = listOf(QueryExecutionState.RUNNING, QueryExecutionState.SUCCEEDED))
        val clock = MutableClock()
        val dataLake = dataLake(athena, clock)

        val result = dataLake.query("SELECT station, liters FROM station_sales")

        assertEquals(listOf("station", "liters"), result.columns)
        assertEquals(listOf(listOf("강남", "120"), listOf("판교", null)), result.rows)
        val request = athena.started.single()
        assertEquals("gscode-app-12", request.workGroup())
        assertEquals("gscode_data", request.queryExecutionContext().database())
        assertEquals("s3://gscode-athena-results-1/app-12/", request.resultConfiguration().outputLocation())

        dataLake.query("SELECT station, liters FROM station_sales")
        assertEquals(1, athena.started.size, "캐시 시간 안에는 다시 조회하지 않습니다.")

        clock.now = clock.now.plus(Duration.ofMinutes(6))
        dataLake.query("SELECT station, liters FROM station_sales")
        assertEquals(2, athena.started.size)
    }

    @Test
    fun `조회가 실패하면 이유를 알리고, 제한 시간을 넘기면 조회를 멈춘다`() {
        val failed = FakeAthena(states = listOf(QueryExecutionState.FAILED), reason = "TABLE_NOT_FOUND")
        val error = assertFailsWith<AthenaQueryException> { dataLake(failed, MutableClock()).query("SELECT 1") }
        assertEquals("TABLE_NOT_FOUND", error.message)

        val clock = MutableClock()
        val slow = FakeAthena(states = listOf(QueryExecutionState.RUNNING), onPoll = { clock.now = clock.now.plusSeconds(61) })
        assertFailsWith<AthenaQueryException> { dataLake(slow, clock).query("SELECT 1") }
        assertTrue(slow.stopped)
    }

    @Test
    fun `하루 한도를 넘어 작업 그룹이 꺼지면 한도를 넘었다고 알린다`() {
        val athena = FakeAthena(states = listOf(QueryExecutionState.SUCCEEDED), disabled = true)
        assertFailsWith<AthenaQuotaExceededException> { dataLake(athena, MutableClock()).query("SELECT 1") }
    }

    @Test
    fun `공개 pod는 데이터 소스 경로를 그대로 쓰고, 확인용 샘플 pod는 읽기는 샘플 경로·쓰기는 앱별 공간으로 바꾼다`() {
        val prod = dataLake(FakeAthena(states = emptyList()), MutableClock())
        assertFalse(prod.isSample)
        assertEquals(S3Location("gscode-data-1", "news/a.xml"), prod.objectLocation("gscode-data-1", "news/a.xml"))
        assertEquals(S3Location("gscode-data-1", "upload/b.pdf"), prod.uploadLocation("gscode-data-1", "upload/b.pdf"))

        val sample =
            dataLake(
                FakeAthena(states = emptyList()),
                MutableClock(),
                settings.copy(
                    database = "gscode_data_sample",
                    sampleBucket = "gscode-sample-data-1",
                    sampleWritePrefix = "apps/app-12/objects/",
                ),
            )
        assertTrue(sample.isSample)
        assertEquals(S3Location("gscode-sample-data-1", "objects/news/a.xml"), sample.objectLocation("gscode-data-1", "news/a.xml"))
        assertEquals(
            S3Location("gscode-sample-data-1", "apps/app-12/objects/upload/b.pdf"),
            sample.uploadLocation("gscode-data-1", "upload/b.pdf"),
        )
    }

    @Test
    fun `값이 없으면 위치도 바꿀 수 없다고 알린다`() {
        val none = DataLake(null, { error("쓰지 않음") }, { error("쓰지 않음") }, Duration.ofMinutes(5))
        assertFalse(none.isSample)
        assertFailsWith<DataLakeUnavailableException> { none.objectLocation("gscode-data-1", "news/a.xml") }
        assertFailsWith<DataLakeUnavailableException> { none.uploadLocation("gscode-data-1", "news/a.xml") }
    }

    private fun dataLake(
        athena: AthenaClient,
        clock: Clock,
        settings: DataLake.Settings = this.settings,
    ) = DataLake(
        settings,
        { athena },
        { S3Client.builder().region(software.amazon.awssdk.regions.Region.US_EAST_2).build() },
        Duration.ofMinutes(5),
        pollInterval = Duration.ZERO,
        clock = clock,
    )

    private class MutableClock(
        var now: Instant = Instant.parse("2026-11-03T00:00:00Z"),
    ) : Clock() {
        override fun getZone() = ZoneOffset.UTC

        override fun withZone(zone: java.time.ZoneId?) = this

        override fun instant(): Instant = now
    }

    /** 상태를 [states] 순서로 돌려주고(마지막 값은 계속), 결과는 열 이름 줄과 두 줄입니다. */
    private class FakeAthena(
        private val states: List<QueryExecutionState>,
        private val reason: String? = null,
        private val onPoll: () -> Unit = {},
        private val disabled: Boolean = false,
    ) : AthenaClient {
        val started = mutableListOf<StartQueryExecutionRequest>()
        var stopped = false
        private var polls = 0

        override fun startQueryExecution(request: StartQueryExecutionRequest): StartQueryExecutionResponse {
            if (disabled) throw InvalidRequestException.builder().message("WorkGroup gscode-app-12 is disabled.").build()
            started += request
            return StartQueryExecutionResponse.builder().queryExecutionId("q-${started.size}").build()
        }

        override fun getQueryExecution(request: GetQueryExecutionRequest): GetQueryExecutionResponse {
            onPoll()
            val state = states[minOf(polls++, states.lastIndex)]
            return GetQueryExecutionResponse
                .builder()
                .queryExecution { it.queryExecutionId(request.queryExecutionId()).status { s -> s.state(state).stateChangeReason(reason) } }
                .build()
        }

        override fun getQueryResults(request: GetQueryResultsRequest): GetQueryResultsResponse =
            GetQueryResultsResponse
                .builder()
                .resultSet {
                    it
                        .resultSetMetadata { m -> m.columnInfo(column("station"), column("liters")) }
                        .rows(row("station", "liters"), row("강남", "120"), row("판교", null))
                }.build()

        override fun stopQueryExecution(request: StopQueryExecutionRequest): StopQueryExecutionResponse {
            stopped = true
            return StopQueryExecutionResponse.builder().build()
        }

        override fun serviceName(): String = "athena"

        override fun close() = Unit

        private fun column(name: String) =
            ColumnInfo
                .builder()
                .name(name)
                .type("varchar")
                .build()

        private fun row(vararg values: String?) = Row.builder().data(values.map { Datum.builder().varCharValue(it).build() }).build()
    }
}
