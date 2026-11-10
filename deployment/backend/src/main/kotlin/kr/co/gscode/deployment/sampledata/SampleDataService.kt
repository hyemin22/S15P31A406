package kr.co.gscode.deployment.sampledata

import kr.co.gscode.deployment.datalake.DataLakeService
import kr.co.gscode.deployment.datasource.domain.DataSource
import kr.co.gscode.deployment.datasource.domain.DataSourcePermission
import kr.co.gscode.deployment.datasource.domain.DataSourceTarget
import kr.co.gscode.deployment.datasource.domain.ObjectStorageLocation
import kr.co.gscode.deployment.datasource.repository.DataSourceRepository
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.manifest.ReleaseDataLake
import kr.co.gscode.deployment.manifest.ReleaseSharedData
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.shareddata.SharedDataService
import org.slf4j.LoggerFactory
import org.springframework.data.repository.findByIdOrNull
import tools.jackson.databind.json.JsonMapper
import java.io.BufferedWriter
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 확인용 release에 적을 샘플 값입니다. 둘 다 null이면 샘플을 받지 않는 앱입니다. */
data class DevSampleValues(
    val sharedData: ReleaseSharedData?,
    val dataLake: ReleaseDataLake?,
)

/**
 * 데이터 소스의 개발용 샘플 데이터셋입니다([ADR 0056](docs/wiki/02-architecture/adr/0056-dev-sample-datasets.md)).
 *
 * - 확인용 배포: 샘플 값([devValues])을 release에 적기 전에 확인용 계정의 샘플 권한을 맞춥니다([prepareDev]). 실패해도 배포는 계속합니다.
 *   권한 맞추기 자체는 [SharedDataService](샘플 DB)·[DataLakeService](샘플 Glue DB·버킷)가 하고, 1분마다 다시 맞춥니다.
 * - 로컬 개발: DS-06([sample])이 샘플의 열·미리보기와 한 파일로 묶은 내려받기 주소를 줍니다.
 */
class SampleDataService(
    private val properties: SampleDataProperties,
    private val dataSourceRepository: DataSourceRepository,
    private val sharedDataService: SharedDataService,
    private val dataLakeService: DataLakeService,
    private val store: SampleDataStore?,
    private val jsonMapper: JsonMapper,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** [app]의 확인용 release에 적을 샘플 값입니다. */
    fun devValues(app: App): DevSampleValues = DevSampleValues(sharedDataService.devReleaseValue(app), dataLakeService.devReleaseValue(app))

    /**
     * 확인용 배포를 커밋하기 전에 샘플 권한을 맞춥니다. 부르는 쪽이 앱 행을 잠그고 부릅니다. 실패하면 경고만 남기고 넘어갑니다.
     * 확인용 배포는 샘플 없이도 뜨고, 주기 정리가 1분 안에 다시 맞춥니다.
     */
    fun prepareDev(app: App) {
        quietly(app, "샘플 DB") { sharedDataService.prepareSample(app) }
        quietly(app, "Athena·오브젝트 스토리지 샘플") { dataLakeService.prepareSample(app) }
    }

    /** DS-06 데이터 소스 하나의 샘플입니다. 없는 데이터 소스면 ERR-DS-01입니다. */
    fun sample(dataSourceId: Long): DataSourceSampleResponse {
        val dataSource =
            dataSourceRepository.findByIdOrNull(dataSourceId) ?: throw BusinessException(ErrorCode.DATA_SOURCE_NOT_REGISTERED)
        val response =
            when (dataSource.target) {
                DataSourceTarget.SHARED_RDBMS -> rdbms(dataSource)
                DataSourceTarget.ATHENA_TABLE -> athena(dataSource)
                DataSourceTarget.OBJECT_STORAGE -> objects(dataSource)
            }
        return fit(response)
    }

    private fun rdbms(dataSource: DataSource): DataSourceSampleResponse {
        val id = checkNotNull(dataSource.id)
        val table = dataSource.key
        if (table == null || DataSourcePermission.PRIVATE_APP_TABLE in dataSource.permissions) {
            return unavailable(dataSource, "앱 전용 DB는 앱이 직접 만드는 DB라 샘플이 없습니다. 로컬 전용 시드를 만들어 쓰세요.")
        }
        if (!sharedDataService.isSampleEnabled) return unavailable(dataSource, NOT_CONFIGURED)
        val columns =
            sharedDataService.sampleColumns(table)
                ?: return unavailable(dataSource, "샘플 DB에 이 테이블($table)의 샘플이 아직 없습니다. 관리자에게 샘플을 요청하세요.")
        val preview = mutableListOf<List<String?>>()
        sharedDataService.readSampleRows(table, properties.previewRows) { row -> preview += row.map { it?.take(PREVIEW_CELL_CHARS) } }
        val download =
            store?.let { store ->
                withTempFile(".csv") { file ->
                    var rows = 0
                    Files.newBufferedWriter(file).use { writer ->
                        writer.csvLine(columns.map { it.first })
                        sharedDataService.readSampleRows(table, properties.exportMaxRows + 1) { row ->
                            rows++
                            if (rows <= properties.exportMaxRows) writer.csvLine(row)
                        }
                    }
                    upload(store, id, file, "$table.csv", "text/csv; charset=utf-8", 1, rows > properties.exportMaxRows)
                }
            }
        return DataSourceSampleResponse(
            dataSourceId = id,
            target = dataSource.target,
            available = true,
            sample = "${sampleDatabase()}.public.$table",
            columns = columns.map { SampleColumn(it.first, it.second) },
            preview = preview,
            download = download,
        )
    }

    private fun athena(dataSource: DataSource): DataSourceSampleResponse {
        val key = dataSource.key ?: return unavailable(dataSource, "테이블명이 없는 데이터 소스입니다.")
        val table = dataLakeService.sampleTable(key) ?: return unavailable(dataSource, NOT_CONFIGURED)
        val columns = table.columns
        val location = table.location
        if (columns == null || location == null) {
            return unavailable(dataSource, "샘플 Glue DB에 이 테이블의 샘플이 없거나 샘플 버킷 밖에 있습니다. 관리자에게 샘플을 요청하세요.")
        }
        return DataSourceSampleResponse(
            dataSourceId = checkNotNull(dataSource.id),
            target = dataSource.target,
            available = true,
            sample = "s3://${location.bucket}/${location.path ?: ""}",
            columns = columns.map { SampleColumn(it.first, it.second) },
            download = zip(dataSource, location, key.substringAfterLast('.')),
        )
    }

    private fun objects(dataSource: DataSource): DataSourceSampleResponse {
        val key = dataSource.key ?: return unavailable(dataSource, "버킷·경로가 없는 데이터 소스입니다.")
        if (!dataLakeService.isSampleEnabled) return unavailable(dataSource, NOT_CONFIGURED)
        val location =
            dataLakeService.sampleObjects(key)
                ?: return unavailable(dataSource, "회사 데이터 버킷 밖의 경로라 샘플이 없습니다.")
        val download = zip(dataSource, location, "objects")
        if (download != null && download.fileCount == 0) {
            return unavailable(dataSource, "샘플 버킷에 이 경로(${location.path})의 샘플 파일이 아직 없습니다. 관리자에게 샘플을 요청하세요.")
        }
        return DataSourceSampleResponse(
            dataSourceId = checkNotNull(dataSource.id),
            target = dataSource.target,
            available = true,
            sample = "s3://${location.bucket}/${location.path ?: ""}",
            download = download,
        )
    }

    /** [location] 아래 파일을 zip 하나로 묶어 올립니다. zip 안의 경로는 [location] 아래 상대 경로입니다. 샘플 버킷이 없으면 null입니다. */
    private fun zip(
        dataSource: DataSource,
        location: ObjectStorageLocation,
        name: String,
    ): SampleDownload? {
        val store = store ?: return null
        val listed = external("샘플 파일 목록") { store.list(location, properties.maxFiles) }
        val files = listed.take(properties.maxFiles)
        var truncated = listed.size > properties.maxFiles
        return withTempFile(".zip") { file ->
            var bytes = 0L
            var count = 0
            ZipOutputStream(Files.newOutputStream(file)).use { zip ->
                for (item in files) {
                    if (bytes + item.size > MAX_ZIP_BYTES) {
                        truncated = true
                        break
                    }
                    val entry = item.key.removePrefix(location.path ?: "").ifEmpty { item.key.substringAfterLast('/') }
                    zip.putNextEntry(ZipEntry(entry))
                    external("샘플 파일 읽기") { store.read(location.bucket, item.key) { it.copyTo(zip) } }
                    zip.closeEntry()
                    bytes += item.size
                    count++
                }
            }
            upload(store, checkNotNull(dataSource.id), file, "$name-sample.zip", "application/zip", count, truncated)
        }
    }

    private fun upload(
        store: SampleDataStore,
        dataSourceId: Long,
        file: Path,
        fileName: String,
        contentType: String,
        fileCount: Int,
        truncated: Boolean,
    ): SampleDownload {
        val safeName = fileName.replace(UNSAFE_FILE_NAME, "_")
        val key = "${SampleDataProperties.EXPORTS_PREFIX}$dataSourceId/${UUID.randomUUID()}.${safeName.substringAfterLast('.')}"
        val size = Files.size(file)
        external("샘플 내보내기 올리기") { store.put(properties.bucket, key, file, contentType) }
        val url = external("샘플 내려받기 주소 만들기") { store.presign(properties.bucket, key, safeName, properties.downloadUrlTtl) }
        return SampleDownload(url, safeName, clock.instant().plus(properties.downloadUrlTtl), fileCount, size, truncated)
    }

    /** MCP 응답 한도 안에 들도록 미리보기 행을 줄입니다. 내려받기 주소(긴 문자열)가 잘리지 않게 하기 위해서입니다. */
    private fun fit(response: DataSourceSampleResponse): DataSourceSampleResponse {
        var current = response
        while (current.preview.isNotEmpty() && jsonMapper.writeValueAsBytes(current).size > MAX_RESPONSE_BYTES) {
            current = current.copy(preview = current.preview.dropLast(1))
        }
        return current
    }

    private fun unavailable(
        dataSource: DataSource,
        reason: String,
    ) = DataSourceSampleResponse(checkNotNull(dataSource.id), dataSource.target, available = false, unavailableReason = reason)

    private fun sampleDatabase(): String = sharedDataService.sampleDatabase ?: properties.database

    private fun <T> withTempFile(
        suffix: String,
        block: (Path) -> T,
    ): T {
        val file = Files.createTempFile("gscode-sample-", suffix)
        try {
            return block(file)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    private fun <T> external(
        action: String,
        block: () -> T,
    ): T =
        try {
            block()
        } catch (e: BusinessException) {
            throw e
        } catch (e: Exception) {
            log.warn("{}에 실패했습니다.", action, e)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }

    private fun quietly(
        app: App,
        what: String,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (e: Exception) {
            log.warn("확인용 배포 전에 {} 권한을 맞추지 못했습니다. 주기 정리가 다시 맞춥니다. projectId={}", what, app.id, e)
        }
    }

    companion object {
        private const val NOT_CONFIGURED = "이 환경에는 이 종류의 샘플 데이터가 설정되지 않았습니다."

        /** 내려받는 파일 이름에 쓰지 않을 글자입니다(Content-Disposition 헤더에 넣음). */
        private val UNSAFE_FILE_NAME = Regex("[^A-Za-z0-9._-]")

        /** 미리보기 칸 하나의 최대 글자 수입니다. */
        private const val PREVIEW_CELL_CHARS = 100

        /** zip 하나에 담는 파일 크기 합의 상한입니다. 넘으면 거기까지만 담고 `truncated`입니다. */
        private const val MAX_ZIP_BYTES = 50L * 1024 * 1024

        /** 응답 JSON 상한입니다. MCP는 text와 structuredContent에 같은 JSON을 두 번 담고 약 9KB에서 자릅니다. */
        private const val MAX_RESPONSE_BYTES = 3_800

        /** RFC 4180 CSV 한 줄입니다. 쉼표·따옴표·줄바꿈이 있는 값은 따옴표로 감쌉니다. 빈 칸(null)은 빈 값입니다. */
        internal fun BufferedWriter.csvLine(values: List<String?>) {
            write(values.joinToString(",") { csvValue(it) })
            write("\r\n")
        }

        internal fun csvValue(value: String?): String {
            if (value == null) return ""
            return if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
                "\"" +
                    value.replace(
                        "\"",
                        "\"\"",
                    ) + "\""
            } else {
                value
            }
        }
    }
}
