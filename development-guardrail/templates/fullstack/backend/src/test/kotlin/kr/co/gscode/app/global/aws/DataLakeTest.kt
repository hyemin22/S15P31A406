package kr.co.gscode.app.global.aws

import kr.co.gscode.app.Application
import org.junit.jupiter.api.Test
import org.springframework.boot.SpringApplication
import org.springframework.util.unit.DataSize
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
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/** Athena·오브젝트 스토리지 연결(ADR 0043)은 값이 있는 공개 pod에서만 쓰고, 같은 SQL은 캐시해 조회 요금을 줄입니다. AWS는 가짜입니다. */
class DataLakeTest {
    private val settings = DataLake.Settings("us-east-2", "gscode-app-12", "gscode_data", "s3://gscode-athena-results-1/app-12/")
    private val sql = "SELECT station, liters FROM station_sales"

    @Test
    fun `같은 SQL이 동시에 여러 번 들어오면 Athena는 한 번만 조회하고 모두 같은 결과를 받는다`() {
        val gate = CountDownLatch(1)
        val athena = FakeAthena(states = listOf(QueryExecutionState.SUCCEEDED), gate = gate)
        val dataLake = dataLake(athena, MutableClock())

        val results = ConcurrentLinkedQueue<Result<AthenaResult>>()
        val workers = startAll(20) { results += runCatching { dataLake.query(sql) } }
        // 한 요청은 Athena 응답을, 나머지는 그 결과를 기다리는 상태가 될 때까지 둔 뒤 Athena 응답을 풉니다.
        awaitUntil("모든 요청이 기다리는 상태") { athena.started.size == 1 && workers.all { it.state == Thread.State.WAITING } }
        gate.countDown()
        workers.forEach { it.join(TimeUnit.SECONDS.toMillis(10)) }

        assertEquals(1, athena.started.size, "같은 SQL은 한 번만 조회합니다.")
        assertEquals(20, results.size)
        assertTrue(results.all { it.getOrNull()?.rows == listOf(listOf("강남", "120"), listOf("판교", null)) })
    }

    @Test
    fun `동시에 기다리던 같은 SQL이 실패하면 모두 같은 오류를 받고, 실패는 기억하지 않아 다음 요청이 다시 조회한다`() {
        val gate = CountDownLatch(1)
        val athena = FakeAthena(states = listOf(QueryExecutionState.FAILED), reason = "TABLE_NOT_FOUND", gate = gate)
        val dataLake = dataLake(athena, MutableClock())

        val results = ConcurrentLinkedQueue<Result<AthenaResult>>()
        val workers = startAll(10) { results += runCatching { dataLake.query(sql) } }
        awaitUntil("모든 요청이 기다리는 상태") { athena.started.size == 1 && workers.all { it.state == Thread.State.WAITING } }
        gate.countDown()
        workers.forEach { it.join(TimeUnit.SECONDS.toMillis(10)) }

        assertEquals(1, athena.started.size)
        assertEquals(10, results.size)
        assertTrue(results.all { (it.exceptionOrNull() as? AthenaQueryException)?.message == "TABLE_NOT_FOUND" })

        assertFailsWith<AthenaQueryException> { dataLake.query(sql) }
        assertEquals(2, athena.started.size, "실패는 기억하지 않습니다.")
    }

    @Test
    fun `서로 다른 SQL은 합치지 않고 각자 조회한다`() {
        val gate = CountDownLatch(1)
        val athena = FakeAthena(states = listOf(QueryExecutionState.SUCCEEDED), gate = gate)
        val dataLake = dataLake(athena, MutableClock())

        val results = ConcurrentLinkedQueue<Result<AthenaResult>>()
        val workers =
            listOf("SELECT 1", "SELECT 2").map { query -> Thread { results += runCatching { dataLake.query(query) } }.apply { start() } }
        awaitUntil("두 SQL이 모두 Athena에 조회됨") { athena.started.size == 2 }
        gate.countDown()
        workers.forEach { it.join(TimeUnit.SECONDS.toMillis(10)) }

        assertEquals(setOf("SELECT 1", "SELECT 2"), athena.started.map { it.queryString() }.toSet())
        assertTrue(results.all { it.isSuccess })
    }

    @Test
    fun `만료 직전에는 기억한 결과를 바로 주면서 한 번만 미리 새로 조회해 만료 순간 기다리지 않게 한다`() {
        val athena = FakeAthena(states = listOf(QueryExecutionState.SUCCEEDED))
        val clock = MutableClock()
        val refresher = QueuedExecutor()
        val dataLake = dataLake(athena, clock, refresher = refresher)
        val start = clock.now

        dataLake.query(sql)
        clock.now = start.plus(Duration.ofMinutes(4)).plusSeconds(20)
        dataLake.query(sql)
        assertEquals(0, refresher.tasks.size, "만료 30초 전까지는 미리 갱신하지 않습니다.")

        clock.now = start.plus(Duration.ofMinutes(4)).plusSeconds(40)
        dataLake.query(sql)
        dataLake.query(sql)
        assertEquals(1, athena.started.size, "기억한 결과를 바로 줍니다.")
        assertEquals(1, refresher.tasks.size, "미리 갱신은 한 번만 시작합니다.")

        refresher.runAll()
        assertEquals(2, athena.started.size)
        clock.now = start.plus(Duration.ofMinutes(5)).plusSeconds(10)
        dataLake.query(sql)
        assertEquals(2, athena.started.size, "미리 새로 조회한 결과가 있어 만료 순간에 다시 조회하지 않습니다.")

        // 새 결과는 이전 만료(5분)부터 5분 동안 쓰므로, 계속 열어 둔 화면도 조회는 5분에 한 번입니다.
        clock.now = start.plus(Duration.ofMinutes(9)).plusSeconds(20)
        dataLake.query(sql)
        assertEquals(0, refresher.tasks.size)
        clock.now = start.plus(Duration.ofMinutes(9)).plusSeconds(40)
        dataLake.query(sql)
        assertEquals(1, refresher.tasks.size)
        assertEquals(2, athena.started.size)
    }

    @Test
    fun `미리 갱신이 실패하면 기억한 결과를 만료까지 쓰고, 만료 뒤에는 다시 조회해 오류를 알린다`() {
        val athena = FakeAthena(states = listOf(QueryExecutionState.SUCCEEDED))
        val clock = MutableClock()
        val refresher = QueuedExecutor()
        val dataLake = dataLake(athena, clock, refresher = refresher)
        val start = clock.now

        val first = dataLake.query(sql)
        athena.failing = true
        clock.now = start.plus(Duration.ofMinutes(4)).plusSeconds(40)
        dataLake.query(sql)
        refresher.runAll()
        assertEquals(2, athena.started.size)

        clock.now = start.plus(Duration.ofMinutes(4)).plusSeconds(50)
        assertEquals(first, dataLake.query(sql))
        assertEquals(0, refresher.tasks.size, "실패한 미리 갱신은 만료 전까지 다시 시작하지 않습니다.")

        clock.now = start.plus(Duration.ofMinutes(5))
        assertFailsWith<AthenaQueryException> { dataLake.query(sql) }
        assertFailsWith<AthenaQueryException> { dataLake.query(sql) }
        assertEquals(4, athena.started.size, "실패는 기억하지 않아 요청마다 다시 조회합니다.")
    }

    @Test
    fun `기억하는 결과가 상한을 넘으면 가장 오래 쓰지 않은 결과부터 지우고, 상한보다 큰 결과는 기억하지 않는다`() {
        val athena = FakeAthena(states = listOf(QueryExecutionState.SUCCEEDED))
        val one = DataLake.sizeOf("SELECT 1", AthenaResult(listOf("station", "liters"), listOf(listOf("강남", "120"), listOf("판교", null))))
        val dataLake = dataLake(athena, MutableClock(), cacheMaxSize = DataSize.ofBytes(one * 2))

        dataLake.query("SELECT 1")
        dataLake.query("SELECT 2")
        dataLake.query("SELECT 1")
        assertEquals(2, athena.started.size, "두 결과는 상한 안이라 기억합니다.")

        dataLake.query("SELECT 3")
        dataLake.query("SELECT 1")
        assertEquals(3, athena.started.size, "가장 최근에 쓴 SELECT 1은 남습니다.")
        dataLake.query("SELECT 2")
        assertEquals(4, athena.started.size, "가장 오래 쓰지 않은 SELECT 2는 지웠습니다.")

        val tiny = FakeAthena(states = listOf(QueryExecutionState.SUCCEEDED))
        val small = dataLake(tiny, MutableClock(), cacheMaxSize = DataSize.ofBytes(one - 1))
        small.query("SELECT 1")
        small.query("SELECT 1")
        assertEquals(2, tiny.started.size, "상한보다 큰 결과는 기억하지 않습니다.")
    }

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
        cacheMaxSize: DataSize = DataSize.ofMegabytes(32),
        refresher: QueuedExecutor = QueuedExecutor(),
    ) = DataLake(
        settings,
        { athena },
        { S3Client.builder().region(software.amazon.awssdk.regions.Region.US_EAST_2).build() },
        Duration.ofMinutes(5),
        pollInterval = Duration.ZERO,
        clock = clock,
        refreshAhead = Duration.ofSeconds(30),
        cacheMaxSize = cacheMaxSize,
        refresher = refresher,
    )

    private fun startAll(
        count: Int,
        work: () -> Unit,
    ): List<Thread> = List(count) { Thread(work) }.onEach { it.start() }

    private fun awaitUntil(
        what: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            if (System.nanoTime() > deadline) fail("10초 안에 $what 이 되지 않았습니다.")
            Thread.sleep(5)
        }
    }

    /** 미리 갱신 작업을 바로 돌리지 않고 모아 두었다가 [runAll]로 돌립니다. */
    private class QueuedExecutor : AbstractExecutorService() {
        val tasks = mutableListOf<Runnable>()
        private var shutdown = false

        override fun execute(command: Runnable) {
            tasks += command
        }

        fun runAll() {
            val queued = tasks.toList()
            tasks.clear()
            queued.forEach { it.run() }
        }

        override fun shutdown() {
            shutdown = true
        }

        override fun shutdownNow(): MutableList<Runnable> {
            shutdown = true
            return tasks.toMutableList().also { tasks.clear() }
        }

        override fun isShutdown() = shutdown

        override fun isTerminated() = shutdown

        override fun awaitTermination(
            timeout: Long,
            unit: TimeUnit,
        ) = true
    }

    private class MutableClock(
        @Volatile var now: Instant = Instant.parse("2026-11-03T00:00:00Z"),
    ) : Clock() {
        override fun getZone() = ZoneOffset.UTC

        override fun withZone(zone: java.time.ZoneId?) = this

        override fun instant(): Instant = now
    }

    /**
     * 상태를 [states] 순서로 돌려주고(마지막 값은 계속), 결과는 열 이름 줄과 두 줄입니다. 여러 스레드가 함께 부를 수 있습니다.
     * [gate]가 있으면 열릴 때까지 상태 확인을 붙잡고, [failing]이면 이유 `REFRESH_FAILED`로 실패합니다.
     */
    private class FakeAthena(
        private val states: List<QueryExecutionState>,
        private val reason: String? = null,
        private val onPoll: () -> Unit = {},
        private val disabled: Boolean = false,
        private val gate: CountDownLatch? = null,
    ) : AthenaClient {
        val started = CopyOnWriteArrayList<StartQueryExecutionRequest>()

        @Volatile var stopped = false

        @Volatile var failing = false
        private val polls = AtomicInteger()

        override fun startQueryExecution(request: StartQueryExecutionRequest): StartQueryExecutionResponse {
            if (disabled) throw InvalidRequestException.builder().message("WorkGroup gscode-app-12 is disabled.").build()
            started += request
            return StartQueryExecutionResponse.builder().queryExecutionId("q-${started.size}").build()
        }

        override fun getQueryExecution(request: GetQueryExecutionRequest): GetQueryExecutionResponse {
            gate?.await()
            onPoll()
            val state = if (failing) QueryExecutionState.FAILED else states[minOf(polls.getAndIncrement(), states.lastIndex)]
            val why = if (failing) "REFRESH_FAILED" else reason
            return GetQueryExecutionResponse
                .builder()
                .queryExecution { it.queryExecutionId(request.queryExecutionId()).status { s -> s.state(state).stateChangeReason(why) } }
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
