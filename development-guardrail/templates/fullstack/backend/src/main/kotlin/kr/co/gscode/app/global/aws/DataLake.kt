package kr.co.gscode.app.global.aws

import org.springframework.beans.factory.DisposableBean
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.util.unit.DataSize
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.athena.AthenaClient
import software.amazon.awssdk.services.athena.model.InvalidRequestException
import software.amazon.awssdk.services.athena.model.QueryExecutionState
import software.amazon.awssdk.services.s3.S3Client
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Athena 조회 결과입니다. 값은 Athena가 돌려준 문자열 그대로이고, 빈 칸은 null입니다. */
data class AthenaResult(
    val columns: List<String>,
    val rows: List<List<String?>>,
)

/**
 * 회사 데이터의 Athena 테이블·오브젝트 스토리지(S3) 연결입니다(ADR 0043).
 *
 * - 배포 플랫폼은 공개 요청이 승인된 공개 pod에 `GSCODE_DATA_LAKE_REGION`·`WORKGROUP`·`DATABASE`·`OUTPUT_LOCATION`을 넣습니다.
 *   AWS 자격은 pod의 Pod Identity로 받고, 데이터 소스로 받은 테이블·경로만 쓸 수 있습니다.
 * - 확인용 배포에는 **개발용 샘플**(관리자가 넣은 지어낸 값, ADR 0056)을 넣습니다. `DATABASE`가 샘플 Glue DB라 SQL에 DB 이름을 적지 않으면
 *   같은 테이블 이름으로 샘플을 조회합니다. 오브젝트 스토리지는 `GSCODE_DATA_LAKE_SAMPLE_BUCKET`이 있어 [isSample]이 true이고, 위치는
 *   [objectLocation](읽기: 샘플 버킷 `objects/<경로>`)·[uploadLocation](쓰기: 앱별 공간 `apps/app-<ID>/objects/<경로>`)으로 바꿔 씁니다.
 * - 값이 없는 실행(로컬 등)에서는 [isAvailable]이 false이고 [query]·[s3]는 [DataLakeUnavailableException]을 던집니다.
 * - Athena 테이블은 읽기만 합니다. 오브젝트 스토리지는 데이터 소스의 세부 권한(읽기·생성·수정·삭제)대로 [s3]로 씁니다.
 * - **Athena는 조회마다 요금이 듭니다**(스캔 TB당 5 USD, 조회마다 최소 10MB). 같은 SQL은 [cacheTtl] 동안 다시 조회하지 않고 기억한 결과를 줍니다.
 *   화면이 짧은 주기로 새로 고쳐도 조회가 늘지 않게 이 캐시를 지우거나 줄이지 않습니다.
 * - 같은 SQL이 동시에 들어오면 첫 요청만 Athena에 조회하고 나머지는 그 결과를 같이 받습니다(single-flight). 서로 다른 SQL은 각자 조회합니다.
 *   실패하면 기다리던 요청 모두 같은 예외를 받고, 실패는 기억하지 않아 다음 요청이 다시 조회합니다.
 * - 만료 [refreshAhead] 전부터는 기억한 결과를 바로 주면서 뒤에서 한 번만 새로 조회해, 만료 순간 화면이 조회를 기다리지 않게 합니다.
 *   새 결과는 이전 결과의 만료 시각부터 [cacheTtl] 동안 쓰므로 계속 열어 둔 화면도 조회 수는 [cacheTtl]마다 한 번 그대로입니다.
 *   그래서 결과는 최대 [cacheTtl] + [refreshAhead] 전에 조회한 값일 수 있습니다.
 * - 기억하는 결과는 모두 합쳐 [cacheMaxSize](추정 메모리)까지이고, 넘으면 가장 오래 쓰지 않은 결과부터 지웁니다. 상한보다 큰 결과 하나는 기억하지 않습니다.
 * - 이 앱의 작업 그룹은 조회 1회 스캔을 100MB로 막고, 하루(한국 시간) 과금량이 5GB(약 500건)를 넘으면 다음 날까지 꺼집니다.
 *   그동안 [query]는 [AthenaQuotaExceededException]이고, 화면은 「오늘 조회 한도를 넘었다」고 안내합니다.
 */
@Component
class DataLake internal constructor(
    private val settings: Settings?,
    athena: () -> AthenaClient,
    s3: () -> S3Client,
    private val cacheTtl: Duration,
    private val pollInterval: Duration = Duration.ofMillis(500),
    private val timeout: Duration = Duration.ofMinutes(1),
    private val clock: Clock = Clock.systemUTC(),
    private val refreshAhead: Duration = Duration.ofSeconds(30),
    private val cacheMaxSize: DataSize = DataSize.ofMegabytes(32),
    private val refresher: ExecutorService = Executors.newVirtualThreadPerTaskExecutor(),
) : DisposableBean {
    /** 배포 플랫폼이 넣은 값입니다. [outputLocation]은 이 앱의 조회 결과 경로(`s3://…/app-<앱 ID>/`)입니다. */
    data class Settings(
        val region: String,
        val workgroup: String,
        val database: String,
        val outputLocation: String,
        /** 확인용 배포의 샘플 버킷입니다. 공개 pod에서는 null입니다. */
        val sampleBucket: String? = null,
        /** 확인용 pod가 쓰는 앱별 공간(`apps/app-<ID>/objects/`)입니다. 공개 pod에서는 null입니다. */
        val sampleWritePrefix: String? = null,
    )

    @Autowired
    constructor(
        @Value("\${gscode.data-lake.region:}") region: String,
        @Value("\${gscode.data-lake.workgroup:}") workgroup: String,
        @Value("\${gscode.data-lake.database:}") database: String,
        @Value("\${gscode.data-lake.output-location:}") outputLocation: String,
        @Value("\${gscode.data-lake.cache-ttl:5m}") cacheTtl: Duration,
        @Value("\${gscode.data-lake.sample-bucket:}") sampleBucket: String,
        @Value("\${gscode.data-lake.sample-write-prefix:}") sampleWritePrefix: String,
        @Value("\${gscode.data-lake.refresh-ahead:30s}") refreshAhead: Duration,
        @Value("\${gscode.data-lake.cache-max-size:32MB}") cacheMaxSize: DataSize,
    ) : this(
        listOf(region, workgroup, database, outputLocation)
            .takeIf { values -> values.all { it.isNotBlank() } }
            ?.let {
                Settings(
                    region,
                    workgroup,
                    database,
                    outputLocation,
                    sampleBucket.ifBlank { null },
                    sampleWritePrefix.ifBlank { null },
                )
            },
        {
            AthenaClient
                .builder()
                .region(Region.of(region))
                .credentialsProvider(DefaultCredentialsProvider.builder().build())
                .build()
        },
        {
            S3Client
                .builder()
                .region(Region.of(region))
                .credentialsProvider(DefaultCredentialsProvider.builder().build())
                .build()
        },
        cacheTtl,
        refreshAhead = refreshAhead,
        cacheMaxSize = cacheMaxSize,
    )

    private class Cached(
        val result: AthenaResult,
        /** 이 시각부터는 이 결과를 쓰지 않고 다시 조회합니다. */
        val expiresAt: Instant,
        /** 추정 메모리(바이트)입니다. */
        val size: Long,
    ) {
        /** 만료 전 미리 갱신을 시작했는지입니다. 결과 하나에 한 번만 시작하고, 실패하면 만료 뒤 요청이 다시 조회합니다. */
        val refreshStarted = AtomicBoolean(false)
    }

    // 클라이언트는 처음 쓸 때 만듭니다. 값이 없는 pod(확인용 배포, 로컬)는 AWS 자격을 찾지 않습니다.
    private val athenaClient: Lazy<AthenaClient> = lazy(athena)
    private val s3Client: Lazy<S3Client> = lazy(s3)

    // 쓴 순서(access order)를 기억해, 상한을 넘으면 가장 오래 쓰지 않은 결과부터 지웁니다. 읽기도 순서를 바꾸므로 cache로 잠급니다.
    private val cache = LinkedHashMap<String, Cached>(16, 0.75f, true)
    private var cacheSize = 0L

    // 지금 조회 중인 SQL입니다. 같은 SQL의 요청은 새로 조회하지 않고 이 결과를 기다립니다.
    private val inFlight = ConcurrentHashMap<String, CompletableFuture<AthenaResult>>()

    // 만료 이만큼 전부터 미리 갱신합니다. 캐시 시간의 절반을 넘지 않습니다.
    private val refreshWindow: Duration = minOf(refreshAhead, cacheTtl.dividedBy(2))

    /** 이 pod가 Athena·오브젝트 스토리지를 쓸 수 있는지입니다. 값이 없는 실행(로컬 등)에서는 false입니다. */
    val isAvailable: Boolean get() = settings != null

    /** 회사 데이터가 아니라 개발용 샘플(확인용 배포)을 쓰는지입니다. 화면에 「샘플 데이터」라고 표시합니다. */
    val isSample: Boolean get() = settings?.sampleBucket != null

    /**
     * 데이터 소스의 버킷·경로([bucket], [key])를 이 pod가 **읽을** 위치로 바꿉니다. 공개 pod는 그대로이고, 확인용 pod는 샘플 버킷의
     * `objects/<key>`입니다. 쓸 수 없는 pod면 [DataLakeUnavailableException]입니다.
     */
    fun objectLocation(
        bucket: String,
        key: String,
    ): S3Location {
        val settings = settings ?: throw DataLakeUnavailableException()
        val sampleBucket = settings.sampleBucket ?: return S3Location(bucket, key)
        return S3Location(sampleBucket, SAMPLE_OBJECTS_PREFIX + key)
    }

    /**
     * 데이터 소스의 버킷·경로([bucket], [key])를 이 pod가 **올리거나 고치거나 지울** 위치로 바꿉니다. 공개 pod는 그대로이고, 확인용 pod는
     * 다른 앱의 샘플을 바꾸지 않도록 앱별 공간 `apps/app-<ID>/objects/<key>`입니다(7일 뒤 지워짐). 앱이 올린 파일을 다시 읽을 때도 이 위치를 씁니다.
     */
    fun uploadLocation(
        bucket: String,
        key: String,
    ): S3Location {
        val settings = settings ?: throw DataLakeUnavailableException()
        val sampleBucket = settings.sampleBucket ?: return S3Location(bucket, key)
        return S3Location(sampleBucket, (settings.sampleWritePrefix ?: "") + key)
    }

    /**
     * Athena에서 [sql]을 조회합니다. 테이블명에 DB를 적지 않으면 회사 데이터 Glue DB에서 찾습니다. 같은 SQL은 [cacheTtl] 동안 기억한 결과이고,
     * 동시에 들어온 같은 SQL은 한 번만 조회해 결과를 나눠 받습니다.
     * 사용자 입력을 SQL 문자열에 이어 붙이지 않습니다. 고를 수 있는 값만 코드에서 정해 넣습니다.
     * 쓸 수 없는 pod면 [DataLakeUnavailableException], 조회가 실패하거나 [timeout]을 넘으면 [AthenaQueryException]입니다.
     */
    fun query(sql: String): AthenaResult {
        val settings = settings ?: throw DataLakeUnavailableException()
        val cached = cached(sql)
        val now = clock.instant()
        if (cached != null && now.isBefore(cached.expiresAt)) {
            if (!now.isBefore(cached.expiresAt.minus(refreshWindow)) && cached.refreshStarted.compareAndSet(false, true)) {
                // 실패해도 기억한 결과는 만료까지 그대로 쓰고, 만료 뒤 요청이 다시 조회하며 오류를 받습니다.
                // 종료 중이라 미리 갱신을 맡길 수 없으면 건너뜁니다.
                runCatching { refresher.execute { load(settings, sql, renewing = cached) } }
            }
            return cached.result
        }
        val pending = load(settings, sql, renewing = null)
        try {
            return pending.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    /** 오브젝트 스토리지(S3) 클라이언트입니다. 데이터 소스로 받은 버킷·경로만 세부 권한대로 쓸 수 있습니다. */
    fun s3(): S3Client {
        if (settings == null) throw DataLakeUnavailableException()
        return s3Client.value
    }

    override fun destroy() {
        refresher.shutdownNow()
        if (athenaClient.isInitialized()) athenaClient.value.close()
        if (s3Client.isInitialized()) s3Client.value.close()
    }

    private fun cached(sql: String): Cached? = synchronized(cache) { cache[sql] }

    /**
     * [sql]을 한 번만 조회합니다(single-flight). 이미 같은 SQL을 조회 중이면 그 결과를 기다리고, 아니면 이 스레드가 조회해 기억합니다.
     * [renewing]은 미리 갱신하는 이전 결과이고, 새 결과는 그 만료 시각부터 [cacheTtl] 동안 씁니다.
     * 그 사이 다른 요청이 쓸 만한 결과를 기억해 두었으면 다시 조회하지 않습니다. 실패는 기다리던 요청에 그대로 전하고 기억하지 않습니다.
     */
    private fun load(
        settings: Settings,
        sql: String,
        renewing: Cached?,
    ): CompletableFuture<AthenaResult> {
        val mine = CompletableFuture<AthenaResult>()
        inFlight.putIfAbsent(sql, mine)?.let { return it }
        try {
            val cached = cached(sql)
            val usable = cached != null && if (renewing != null) cached !== renewing else clock.instant().isBefore(cached.expiresAt)
            if (cached != null && usable) {
                mine.complete(cached.result)
            } else {
                val result = run(settings, sql)
                val now = clock.instant()
                val from = renewing?.expiresAt?.takeIf { it.isAfter(now) } ?: now
                // 기억한 뒤에 조회 중 표시를 지워, 그 사이에 온 요청이 다시 조회하지 않게 합니다.
                remember(sql, Cached(result, from.plus(cacheTtl), sizeOf(sql, result)))
                mine.complete(result)
            }
        } catch (e: Throwable) {
            mine.completeExceptionally(e)
        } finally {
            inFlight.remove(sql, mine)
        }
        return mine
    }

    /** 결과를 기억하고, 모두 합쳐 [cacheMaxSize]를 넘으면 가장 오래 쓰지 않은 결과부터 지웁니다. 상한보다 큰 결과는 기억하지 않습니다. */
    private fun remember(
        sql: String,
        entry: Cached,
    ) {
        val limit = cacheMaxSize.toBytes()
        synchronized(cache) {
            cache.remove(sql)?.let { cacheSize -= it.size }
            if (entry.size > limit) return
            cache[sql] = entry
            cacheSize += entry.size
            val oldest = cache.entries.iterator()
            while (cacheSize > limit && oldest.hasNext()) {
                val evicted = oldest.next()
                oldest.remove()
                cacheSize -= evicted.value.size
            }
        }
    }

    private fun run(
        settings: Settings,
        sql: String,
    ): AthenaResult {
        val athena = athenaClient.value
        val id =
            try {
                athena
                    .startQueryExecution {
                        it
                            .queryString(sql)
                            .workGroup(settings.workgroup)
                            .queryExecutionContext { context -> context.database(settings.database) }
                            .resultConfiguration { result -> result.outputLocation(settings.outputLocation) }
                    }.queryExecutionId()
            } catch (e: InvalidRequestException) {
                // 하루 한도를 넘으면 배포 플랫폼이 이 앱의 작업 그룹을 끕니다(한국 시간 다음 날 다시 켬).
                if (e.message?.contains("disabled", ignoreCase = true) == true) throw AthenaQuotaExceededException()
                throw e
            }
        val deadline = clock.instant().plus(timeout)
        while (true) {
            val status = athena.getQueryExecution { it.queryExecutionId(id) }.queryExecution().status()
            when (status.state()) {
                QueryExecutionState.SUCCEEDED -> break
                QueryExecutionState.FAILED, QueryExecutionState.CANCELLED ->
                    throw AthenaQueryException(status.stateChangeReason() ?: "Athena 조회가 ${status.state()} 상태로 끝났습니다.")
                else -> Unit
            }
            if (clock.instant().isAfter(deadline)) {
                athena.stopQueryExecution { it.queryExecutionId(id) }
                throw AthenaQueryException("Athena 조회가 ${timeout.toSeconds()}초 안에 끝나지 않아 멈췄습니다.")
            }
            Thread.sleep(pollInterval.toMillis())
        }
        return results(athena, id)
    }

    /** 결과를 모두 읽습니다. 첫 줄은 열 이름입니다. 결과가 [MAX_ROWS]를 넘으면 실패로 봅니다(조회에 조건·LIMIT을 넣어야 함). */
    private fun results(
        athena: AthenaClient,
        id: String,
    ): AthenaResult {
        val rows = mutableListOf<List<String?>>()
        var columns: List<String> = emptyList()
        var token: String? = null
        do {
            val page = athena.getQueryResults { it.queryExecutionId(id).nextToken(token) }
            if (columns.isEmpty()) {
                columns =
                    page
                        .resultSet()
                        .resultSetMetadata()
                        .columnInfo()
                        .map { it.name() }
            }
            page.resultSet().rows().forEach { row -> rows += row.data().map { it.varCharValue() } }
            if (rows.size > MAX_ROWS + 1) throw AthenaQueryException("Athena 조회 결과가 ${MAX_ROWS}줄을 넘습니다. 조건이나 LIMIT을 넣어 주세요.")
            token = page.nextToken()
        } while (token != null)
        // SELECT 결과의 첫 줄은 열 이름입니다.
        val data = if (rows.firstOrNull() == columns) rows.drop(1) else rows
        return AthenaResult(columns, data)
    }

    companion object {
        /** 한 번에 읽는 결과의 최대 줄 수입니다. 화면에 보여 줄 만큼만 조회합니다. */
        const val MAX_ROWS = 10_000

        // 캐시 상한에 쓰는 대략의 메모리 추정치입니다(64비트 JVM). 문자열은 참조 8바이트 + 객체 40바이트 + 글자마다 2바이트로 봅니다.
        private const val ENTRY_OVERHEAD = 200L
        private const val ROW_OVERHEAD = 40L
        private const val REFERENCE = 8L

        private fun sizeOfText(text: String?): Long = if (text == null) REFERENCE else REFERENCE + 40L + 2L * text.length

        /** [sql]의 결과 [result]를 기억하는 데 드는 메모리를 대략 셉니다. 캐시 상한(`cacheMaxSize`)을 이 값의 합으로 지킵니다. */
        internal fun sizeOf(
            sql: String,
            result: AthenaResult,
        ): Long =
            ENTRY_OVERHEAD + sizeOfText(sql) + result.columns.sumOf { sizeOfText(it) } +
                result.rows.sumOf { row -> ROW_OVERHEAD + row.sumOf { sizeOfText(it) } }

        /** 샘플 버킷에서 오브젝트 스토리지 샘플을 두는 접두사입니다(ADR 0056). */
        const val SAMPLE_OBJECTS_PREFIX = "objects/"
    }
}

/** S3 버킷과 객체 키입니다. [DataLake.objectLocation]·[DataLake.uploadLocation]이 돌려줍니다. */
data class S3Location(
    val bucket: String,
    val key: String,
)

/** Athena·오브젝트 스토리지를 쓸 수 없는 실행입니다. 화면에는 「확인용 배포·공개 승인 뒤에 쓸 수 있는 데이터」라고 안내합니다. */
class DataLakeUnavailableException : IllegalStateException("Athena·오브젝트 스토리지 연결 정보가 없습니다. 확인용 배포에서는 샘플을, 공개 승인 뒤에는 회사 데이터를 씁니다.")

/** 이 앱의 오늘(한국 시간) Athena 조회 한도를 넘었습니다. 다음 날 0시에 다시 쓸 수 있습니다. */
class AthenaQuotaExceededException : IllegalStateException("오늘 Athena 조회 한도를 넘었습니다. 내일 0시(한국 시간)에 다시 조회할 수 있습니다.")

/** Athena 조회가 실패했거나 너무 오래 걸렸습니다. */
class AthenaQueryException(
    message: String,
) : IllegalStateException(message)
