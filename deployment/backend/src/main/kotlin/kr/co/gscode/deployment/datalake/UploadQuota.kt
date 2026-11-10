package kr.co.gscode.deployment.datalake

import kr.co.gscode.deployment.datasource.domain.ObjectStorageLocation
import org.slf4j.LoggerFactory
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.iam.IamClient
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ArrayNode
import java.net.URLDecoder
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 쓰기 가능한 폴더 하나의 사용량입니다. [stoppedEarly]면 한도에 닿아 끝까지 세지 않았습니다. */
data class FolderUsage(
    val bytes: Long,
    val files: Long,
    val uploadsToday: Long,
    val stoppedEarly: Boolean = false,
)

/** 회사 데이터 버킷의 폴더 사용량을 셉니다. 지난 버전도 저장 요금이 붙어 함께 세고, 삭제 표시는 세지 않습니다. */
fun interface ObjectStorageUsage {
    /** [since] 뒤에 생긴 버전을 오늘 업로드로 셉니다. 용량이 [stopAtBytes]나 파일 수가 [stopAtFiles]에 닿으면 그만 셉니다. */
    fun measure(
        location: ObjectStorageLocation,
        since: Instant,
        stopAtBytes: Long,
        stopAtFiles: Long,
    ): FolderUsage
}

/** 공용 역할에 붙은 업로드 차단 정책(Terraform `gscode-app-data-upload-block`)입니다. 배포 플랫폼만 내용을 바꿉니다. */
interface UploadBlockPolicy {
    /** 지금 적용된 정책 문서입니다. */
    fun current(): String

    /** 정책 문서를 [document]로 바꿉니다(새 기본 버전). */
    fun replace(document: String)
}

/**
 * 오브젝트 스토리지 업로드 한도(ADR 0043 4절)입니다. 쓰기 권한(생성·수정)으로 공개 승인된 폴더마다 [INTERVAL]마다 사용량을 세고,
 * 한도를 넘은 폴더는 공용 역할의 업로드 차단 정책에 `s3:PutObject` 거부로 넣습니다. 읽기·삭제는 막지 않습니다.
 *
 * - 한도: 폴더 전체 용량(지난 버전 포함), 하루(한국 시간) 업로드 수(버전 관리라 업로드 한 번이 버전 하나), 파일 수(지난 버전 포함).
 *   파일 수 한도는 세는 목록 요청(1,000개마다 한 번, 요금 있음)을 한 번에 10번 안쪽으로 묶습니다.
 * - 같은 폴더를 여러 앱이 쓰면 그 폴더에 쓰는 앱이 모두 막힙니다. 용량·파일 수는 관리자가 지우거나 지난 버전이 30일 뒤 지워지면,
 *   업로드 수는 다음 날 0시에 풀립니다.
 * - IAM 정책은 요청할 때마다 평가되므로 pod가 이미 받은 자격에도 곧바로 적용됩니다. 공용 역할의 권한 경계(Terraform)가 있어
 *   이 정책에 허용 문장이 들어가도 권한이 넓어지지 않습니다.
 * - 개발용 샘플의 앱별 공간(ADR 0056)도 같은 방식으로 셉니다. 그때는 [folders]가 앱별 공간(`apps/app-<앱 ID>/objects/`)이고,
 *   [policy]는 샘플 공용 역할에 붙은 정책이며, 정책이 상한을 넘으면 [fallbackPrefix](`apps/`) 아래 업로드만 막습니다.
 */
class UploadQuota(
    private val usage: ObjectStorageUsage,
    private val policy: UploadBlockPolicy,
    private val bucket: String,
    private val folderBytes: Long,
    private val dailyUploads: Long,
    private val maxFiles: Long,
    private val folders: () -> Collection<ObjectStorageLocation>,
    /** 로그에 쓰는 이름입니다(회사 데이터 폴더, 개발용 샘플 앱별 공간). */
    private val label: String = "회사 데이터 폴더",
    /** 막을 폴더가 너무 많아 정책이 상한을 넘을 때 업로드를 막을 버킷 안 경로입니다. 비우면 버킷 전체입니다. */
    private val fallbackPrefix: String = "",
    private val jsonMapper: JsonMapper = JsonMapper.builder().build(),
    private val clock: Clock = Clock.systemUTC(),
    private val zone: ZoneId = ZoneId.of("Asia/Seoul"),
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 사용량을 세고 차단 정책을 맞춥니다. 막은 폴더를 돌려줍니다. 어느 폴더든 세지 못하면 정책을 바꾸지 않습니다(실수로 풀지 않음). */
    @Synchronized
    fun check(): Set<ObjectStorageLocation> {
        val since = LocalDate.ofInstant(clock.instant(), zone).atStartOfDay(zone).toInstant()
        val blocked =
            folders()
                .filter { it.bucket == bucket }
                .distinct()
                .filter { location ->
                    val measured = usage.measure(location, since, folderBytes, maxFiles)
                    val over = measured.bytes >= folderBytes || measured.files >= maxFiles || measured.uploadsToday >= dailyUploads
                    if (over) {
                        log.warn(
                            "업로드 한도를 넘어 {} 업로드를 막습니다. folder={} mb={} files={} uploadsToday={}",
                            label,
                            location,
                            measured.bytes / AthenaUsageMeter.MB,
                            measured.files,
                            measured.uploadsToday,
                        )
                    }
                    over
                }.toSet()
        val document = render(blocked)
        if (!same(policy.current(), document)) {
            policy.replace(document)
            log.info("업로드 차단 정책을 바꿨습니다. target={} blocked={}", label, blocked.size)
        }
        return blocked
    }

    /** 막을 폴더가 없어도 정책에는 문장이 하나 있어야 하므로, 없는 경로 하나를 거부합니다. 너무 길면 버킷 전체의 업로드를 막습니다. */
    fun render(blocked: Set<ObjectStorageLocation>): String {
        val resources =
            blocked.map(DataLakePolicy::objectArn).sorted().ifEmpty { listOf("arn:aws:s3:::$bucket/$NONE") }
        val document = document(resources)
        if (document.length <= MAX_LENGTH) return document
        log.warn("막을 {}가 많아 버킷 {}/{} 아래 업로드를 모두 막습니다. blocked={}", label, bucket, fallbackPrefix, blocked.size)
        return document(listOf("arn:aws:s3:::$bucket/$fallbackPrefix*"))
    }

    private fun document(resources: List<String>): String {
        val root = jsonMapper.createObjectNode().put("Version", "2012-10-17")
        root
            .putArray("Statement")
            .addObject()
            .put("Sid", "BlockFullUploadFolders")
            .put("Effect", "Deny")
            .put("Action", "s3:PutObject")
            .set("Resource", jsonMapper.valueToTree<ArrayNode>(resources))
        return jsonMapper.writeValueAsString(root)
    }

    private fun same(
        current: String,
        desired: String,
    ): Boolean =
        try {
            val text = if (current.startsWith("%")) URLDecoder.decode(current, Charsets.UTF_8) else current
            jsonMapper.readTree(text) == jsonMapper.readTree(desired)
        } catch (e: JacksonException) {
            false
        }

    companion object {
        /** 업로드 수 확인 간격입니다. 목록 요청 요금 때문에 Athena 사용량(1분)보다 깁니다. */
        val INTERVAL: java.time.Duration = java.time.Duration.ofMinutes(5)

        /** 고객 관리 IAM 정책 문서의 글자 수 상한입니다. */
        const val MAX_LENGTH = 6144

        /** 막을 폴더가 없을 때 거부하는 없는 경로입니다. */
        const val NONE = ".gscode-upload-block-none"
    }
}

/** 운영: S3 `ListObjectVersions`로 셉니다. 파일 하나면 그 키만, 폴더면 그 아래, 버킷이면 전체입니다. */
class S3ObjectStorageUsage(
    private val s3: S3Client,
) : ObjectStorageUsage {
    override fun measure(
        location: ObjectStorageLocation,
        since: Instant,
        stopAtBytes: Long,
        stopAtFiles: Long,
    ): FolderUsage {
        val path = location.path
        var bytes = 0L
        var files = 0L
        var today = 0L
        val pages =
            s3.listObjectVersionsPaginator {
                it.bucket(location.bucket).prefix(path).maxKeys(PAGE_SIZE)
            }
        for (page in pages) {
            page
                .versions()
                .filter { path == null || path.endsWith("/") || it.key() == path }
                .forEach {
                    bytes += it.size() ?: 0
                    files += 1
                    if (!it.lastModified().isBefore(since)) today += 1
                }
            if (bytes >= stopAtBytes || files >= stopAtFiles) return FolderUsage(bytes, files, today, stoppedEarly = true)
        }
        return FolderUsage(bytes, files, today)
    }

    companion object {
        private const val PAGE_SIZE = 1000

        fun createClient(region: String): S3Client =
            S3Client
                .builder()
                .region(Region.of(region))
                .credentialsProvider(DefaultCredentialsProvider.builder().build())
                .build()
    }
}

/** 운영: 고객 관리 정책의 새 버전을 만들어 기본으로 둡니다. 버전은 5개까지라 가장 오래된 기본 아닌 버전부터 지웁니다. */
class IamUploadBlockPolicy(
    private val iam: IamClient,
    private val policyArn: String,
) : UploadBlockPolicy {
    override fun current(): String {
        val version = iam.getPolicy { it.policyArn(policyArn) }.policy().defaultVersionId()
        return iam
            .getPolicyVersion { it.policyArn(policyArn).versionId(version) }
            .policyVersion()
            .document()
    }

    override fun replace(document: String) {
        val versions = iam.listPolicyVersions { it.policyArn(policyArn) }.versions()
        if (versions.size >= MAX_VERSIONS) {
            versions
                .filter { it.isDefaultVersion != true }
                .minByOrNull { it.createDate() }
                ?.let { old -> iam.deletePolicyVersion { it.policyArn(policyArn).versionId(old.versionId()) } }
        }
        iam.createPolicyVersion { it.policyArn(policyArn).policyDocument(document).setAsDefault(true) }
    }

    companion object {
        private const val MAX_VERSIONS = 5

        /** IAM은 전역 서비스라 리전 aws-global을 씁니다. */
        fun createClient(): IamClient =
            IamClient
                .builder()
                .region(Region.AWS_GLOBAL)
                .credentialsProvider(DefaultCredentialsProvider.builder().build())
                .build()
    }
}
