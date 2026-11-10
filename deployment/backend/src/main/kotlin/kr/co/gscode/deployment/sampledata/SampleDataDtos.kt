package kr.co.gscode.deployment.sampledata

import kr.co.gscode.deployment.datasource.domain.DataSourceTarget
import java.time.Instant

/**
 * DS-06 데이터 소스 개발용 샘플입니다([ADR 0054](docs/wiki/02-architecture/adr/0054-dev-sample-datasets.md) 4절).
 *
 * - [available]이 false면 샘플이 없거나 기능이 꺼진 것이고 [unavailableReason]에 이유가 있습니다.
 * - [sample]은 확인용 pod가 읽는 샘플 위치(`gscode_data_sample.public.t`, `gscode_data_sample.t`, `s3://버킷/objects/경로`)입니다.
 * - [columns]는 공용 PostgreSQL·Athena 테이블의 열이고, [preview]는 공용 PostgreSQL 앞 몇 행입니다(값은 문자열, 빈 칸은 null).
 * - [download]는 샘플 전체를 한 파일(공용 PostgreSQL은 CSV, 그 밖은 zip)로 받는 주소입니다. 샘플 버킷을 설정하지 않으면 null입니다.
 */
data class DataSourceSampleResponse(
    val dataSourceId: Long,
    val target: DataSourceTarget,
    val available: Boolean,
    val unavailableReason: String? = null,
    val sample: String? = null,
    val columns: List<SampleColumn> = emptyList(),
    val preview: List<List<String?>> = emptyList(),
    val download: SampleDownload? = null,
)

data class SampleColumn(
    val name: String,
    val type: String,
)

/**
 * 샘플 내려받기 주소입니다. [url]은 [expiresAt]까지 로그인 없이 쓰는 S3 presigned URL이라 그대로 내려받기에만 쓰고 저장하거나 공유하지 않습니다.
 * [fileCount]·[bytes]는 담은 파일 수·크기이고, [truncated]가 true면 한도(행 수·파일 수·크기)에서 잘린 것입니다.
 */
data class SampleDownload(
    val url: String,
    val fileName: String,
    val expiresAt: Instant,
    val fileCount: Int,
    val bytes: Long,
    val truncated: Boolean,
)
