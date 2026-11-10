package kr.co.gscode.deployment.datalake

import kr.co.gscode.deployment.datasource.domain.ObjectStorageLocation
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.glue.GlueClient
import software.amazon.awssdk.services.glue.model.AccessDeniedException
import software.amazon.awssdk.services.glue.model.EntityNotFoundException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/** Athena 테이블 데이터 소스의 `key`(`테이블` 또는 `DB.테이블`)를 나눈 값입니다. Glue 이름은 소문자라 소문자로 맞춥니다. */
data class AthenaTableName(
    val database: String,
    val table: String,
) {
    companion object {
        private val NAME = Regex("^[a-z0-9_]{1,255}$")

        /** 형식이 맞지 않으면 null입니다. DB를 적지 않으면 [defaultDatabase]입니다. */
        fun parse(
            key: String,
            defaultDatabase: String,
        ): AthenaTableName? {
            val parts = key.trim().lowercase().split('.')
            val name =
                when (parts.size) {
                    1 -> AthenaTableName(defaultDatabase, parts[0])
                    2 -> AthenaTableName(parts[0], parts[1])
                    else -> return null
                }
            return name.takeIf { NAME.matches(it.database) && NAME.matches(it.table) }
        }
    }
}

/** Glue 데이터 카탈로그에서 Athena 테이블의 데이터 위치를 읽습니다. */
interface AthenaTableCatalog {
    /** 테이블의 S3 위치(폴더)입니다. 테이블이 없거나 S3 위치가 아니면 null입니다. 잠시 기억한 값일 수 있습니다. */
    fun location(name: AthenaTableName): ObjectStorageLocation?

    /** [location]과 같지만 기억한 값을 쓰지 않습니다. 데이터 소스 등록·수정의 확인에 씁니다. */
    fun freshLocation(name: AthenaTableName): ObjectStorageLocation?

    /**
     * 테이블의 열 이름과 타입입니다(일반 열 다음 분할 열). 테이블이 없으면 null입니다. 샘플 내려받기(DS-06)에서 씁니다.
     * 기억한 값을 쓰지 않습니다.
     */
    fun columns(name: AthenaTableName): List<Pair<String, String>>? = null

    companion object {
        /** `s3://버킷/폴더/`를 버킷과 폴더로 나눕니다. 폴더는 `/`로 끝나게 맞춥니다. S3 주소가 아니면 null입니다. */
        fun parseLocation(location: String?): ObjectStorageLocation? {
            val trimmed = location?.trim() ?: return null
            if (!trimmed.startsWith(S3_SCHEME)) return null
            val rest = trimmed.removePrefix(S3_SCHEME).trimEnd('/')
            if (rest.isEmpty()) return null
            val parsed = ObjectStorageLocation.of(rest)
            return parsed.copy(path = parsed.path?.let { "$it/" })
        }

        private const val S3_SCHEME = "s3://"
    }
}

/**
 * 운영: Glue `GetTable`로 위치를 읽고 [ttl] 동안 기억합니다. 주기 정리(1분)가 테이블마다 Glue를 부르면 무료 요청 범위(월 100만 건)를
 * 넘을 수 있어서입니다. 데이터 소스 등록·수정의 확인은 [freshLocation]으로 기억한 값을 쓰지 않습니다.
 */
class GlueAthenaTableCatalog(
    private val glue: GlueClient,
    private val ttl: Duration,
    private val clock: Clock = Clock.systemUTC(),
) : AthenaTableCatalog {
    private data class Cached(
        val location: ObjectStorageLocation?,
        val readAt: Instant,
    )

    private val cache = ConcurrentHashMap<AthenaTableName, Cached>()

    override fun location(name: AthenaTableName): ObjectStorageLocation? {
        val cached = cache[name]
        if (cached != null && Duration.between(cached.readAt, clock.instant()) < ttl) return cached.location
        return freshLocation(name)
    }

    override fun freshLocation(name: AthenaTableName): ObjectStorageLocation? {
        val location =
            try {
                AthenaTableCatalog.parseLocation(
                    glue
                        .getTable { it.databaseName(name.database).name(name.table) }
                        .table()
                        .storageDescriptor()
                        ?.location(),
                )
            } catch (e: EntityNotFoundException) {
                null
            } catch (e: AccessDeniedException) {
                // 배포 플랫폼 역할은 회사 데이터 Glue DB(Terraform)만 읽습니다. 다른 DB의 테이블은 앱도 읽을 수 없어 없는 것으로 봅니다.
                null
            }
        cache[name] = Cached(location, clock.instant())
        return location
    }

    override fun columns(name: AthenaTableName): List<Pair<String, String>>? =
        try {
            val table = glue.getTable { it.databaseName(name.database).name(name.table) }.table()
            (table.storageDescriptor()?.columns().orEmpty() + table.partitionKeys().orEmpty()).map { it.name() to it.type() }
        } catch (e: EntityNotFoundException) {
            null
        } catch (e: AccessDeniedException) {
            null
        }

    companion object {
        fun createClient(region: String): GlueClient =
            GlueClient
                .builder()
                .region(Region.of(region))
                .credentialsProvider(DefaultCredentialsProvider.builder().build())
                .build()
    }
}
