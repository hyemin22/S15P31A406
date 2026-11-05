package kr.co.gscode.deployment.appdb

import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.common.rules.S3RuleStore
import kr.co.gscode.deployment.appenv.ProcessKubectlRunner
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.staticfile.S3StaticFileStore
import kr.co.gscode.deployment.staticfile.StaticFileProperties
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.ecr.EcrClient
import software.amazon.awssdk.services.ecr.model.ImageAlreadyExistsException
import software.amazon.awssdk.services.ecr.model.ImageIdentifier
import software.amazon.awssdk.services.ecr.model.ImageTagAlreadyExistsException
import software.amazon.awssdk.services.ecr.model.RepositoryNotFoundException
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.Delete
import software.amazon.awssdk.services.s3.model.ObjectIdentifier
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** 삭제한 앱 전용 Namespace·이미지 저장소·백업을 정리한다. 다른 앱이 참조하는 산출물은 보존한다. */
@Component
class AppPurgeResources(
    private val properties: AppDbProperties,
    private val jdbc: JdbcTemplate,
    private val json: JsonMapper,
    private val staticFiles: StaticFileProperties,
    private val guides: RuleStorageProperties,
    @Value("\${gscode.app-cleanup.registry:}") private val registry: String,
) {
    /** 테스트에서 가짜 ECR로 바꿀 수 있게 하위 클래스에 연다. */
    protected val ecr: EcrClient by lazy { EcrClient.builder().region(Region.of(properties.region)).build() }
    private val s3 by lazy {
        S3Client
            .builder()
            .region(Region.of(properties.region))
            .apply {
                if (properties.backup.endpoint.isNotBlank()) {
                    endpointOverride(URI.create(properties.backup.endpoint))
                    forcePathStyle(true)
                }
                if (properties.backup.accessKey.isNotBlank()) {
                    credentialsProvider(
                        software.amazon.awssdk.auth.credentials.StaticCredentialsProvider.create(
                            software.amazon.awssdk.auth.credentials.AwsBasicCredentials.create(
                                properties.backup.accessKey,
                                properties.backup.secretKey,
                            ),
                        ),
                    )
                }
            }.build()
    }

    /** 중단 이미지에 승인 이미지와 같은 보호 태그를 붙여 일반 개발 이미지 정리 대상에서 제외한다. */
    fun protect(
        appId: Long,
        images: List<String>,
    ) {
        images.distinct().filter { it.contains(".dkr.ecr.") }.forEach { image ->
            val matched = ECR_REFERENCE.matchEntire(image) ?: error("앱 ECR 참조 형식이 올바르지 않습니다")
            val (account, region, repository) = matched.destructured
            require(region == properties.region && repository.substringAfterLast('/').endsWith("-$appId"))
            val digest = image.substringAfter('@', "")
            require(digest.startsWith("sha256:")) { "복구 이미지는 digest로 고정해야 합니다" }
            val result =
                ecr.batchGetImage {
                    it
                        .registryId(account)
                        .repositoryName(repository)
                        .imageIds(ImageIdentifier.builder().imageDigest(digest).build())
                }
            // 같은 digest에 태그가 여럿이면 ECR은 태그마다 한 건씩 돌려준다. manifest는 같으므로 첫 건을 쓴다.
            check(
                result.failures().isEmpty() &&
                    result.images().isNotEmpty() &&
                    result.images().all { it.imageId()?.imageDigest() == digest },
            ) { "복구할 ECR 이미지를 확인하지 못했습니다" }
            val saved = result.images().first()
            try {
                ecr.putImage {
                    it
                        .registryId(account)
                        .repositoryName(repository)
                        .imageManifest(saved.imageManifest())
                        .imageManifestMediaType(saved.imageManifestMediaType())
                        .imageTag("release-stopped-${digest.removePrefix("sha256:")}")
                }
            } catch (_: ImageAlreadyExistsException) {
                // digest로 태그를 정하므로 같은 이미지가 이미 보호되었습니다.
            } catch (_: ImageTagAlreadyExistsException) {
                // IMMUTABLE 저장소에서 같은 digest 태그를 다시 요청했습니다.
            }
        }
    }

    /**
     * Argo CD의 앱 Application이 모두 사라진 다음 해당 앱 Namespace만 지운다.
     * Application이 남아 있거나 Namespace가 아직 지워지는 중이면 409 ERR-SVC-05로 다시 시도하게 한다.
     */
    fun removeNamespace(appId: Long) {
        require(appId > 0)
        val namespace = AppDbNames.namespace(appId)
        if (properties.kubeContext.isBlank()) {
            val (status, body) = clusterRequest("GET", "/apis/argoproj.io/v1alpha1/namespaces/argocd/applications")
            check(status == 200) { "Argo CD 자원 제거를 확인하지 못했습니다" }
            checkPending(
                json.readTree(body).path("items").none {
                    it
                        .path("spec")
                        .path("destination")
                        .path("namespace")
                        .asString() == namespace
                },
            ) { "Argo CD가 앱 자원을 아직 제거하고 있습니다" }
            val deleted = clusterRequest("DELETE", "/api/v1/namespaces/$namespace").first
            check(deleted == 404 || deleted in 200..299) { "앱 Namespace 삭제 요청이 실패했습니다" }
            checkPending(clusterRequest("GET", "/api/v1/namespaces/$namespace").first == 404) { "앱 Namespace 삭제가 아직 끝나지 않았습니다" }
            return
        }
        val runner = ProcessKubectlRunner(properties.kubectl)
        val context = if (properties.kubeContext.isBlank()) emptyList() else listOf("--context", properties.kubeContext)
        val result = runner.run(context + listOf("get", "applications.argoproj.io", "-n", "argocd", "-o", "json"), null)
        check(result.exitCode == 0) { "Argo CD 자원 제거를 확인하지 못했습니다" }
        val applications = json.readTree(result.stdout).path("items")
        checkPending(
            applications.none {
                it
                    .path("spec")
                    .path("destination")
                    .path("namespace")
                    .asString() == namespace
            },
        ) {
            "Argo CD가 앱 자원을 아직 제거하고 있습니다"
        }
        val deleted =
            runner.run(
                context + listOf("delete", "namespace", namespace, "--ignore-not-found=true", "--wait=true", "--timeout=10s"),
                null,
            )
        check(deleted.exitCode == 0) { "앱 Namespace 삭제가 아직 끝나지 않았습니다" }
    }

    private fun clusterRequest(
        method: String,
        path: String,
    ): Pair<Int, String> {
        val directory = Path.of("/var/run/secrets/kubernetes.io/serviceaccount")
        val certificate =
            Files.newInputStream(directory.resolve("ca.crt")).use {
                CertificateFactory.getInstance("X.509").generateCertificate(it)
            }
        val keys =
            KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null)
                setCertificateEntry("cluster", certificate)
            }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }
        val ssl = SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
        val connection = URI.create("https://kubernetes.default.svc$path").toURL().openConnection() as HttpsURLConnection
        try {
            connection.sslSocketFactory = ssl.socketFactory
            connection.connectTimeout = 5000
            connection.readTimeout = 10000
            connection.requestMethod = method
            connection.setRequestProperty("Authorization", "Bearer ${Files.readString(directory.resolve("token")).trim()}")
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            return status to stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        } finally {
            connection.disconnect()
        }
    }

    /** 최종 삭제(INT-10)가 쓴다. 앱 전용 이미지 저장소([removeImages])와 앱 DB 백업을 지운다. 버킷 자체와 공용 리소스는 지우지 않는다. */
    fun removeArtifacts(
        appId: Long,
        images: List<String>,
    ) {
        removeImages(appId, images)
        if (properties.backup.bucket.isNotBlank()) {
            listOf("stopped/$appId/", "backup/$appId/").forEach { prefix -> deleteVersions(prefix) }
        }
    }

    /**
     * 프로젝트 삭제(PROJ-09)·이관(PROJ-10)으로 폐기하는 앱의 이미지 저장소를 지운다(S15P31A406-520). 앱 DB 백업은 지우지 않는다.
     * ECR 오류는 ERR-COMMON-07(502)로 바꾼다. 호출하는 쪽은 앱 상태를 그대로 두므로 다시 요청하면 남은 저장소부터 지운다.
     */
    fun removeImages(app: App) {
        val appId = checkNotNull(app.id)
        try {
            removeImages(appId, imagesOf(app))
        } catch (e: SdkException) {
            log.error("앱 이미지 저장소를 지우지 못했습니다. appId={}", appId, e)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
    }

    /** 앱이 만든 이미지 참조다. 공개 요청마다 남긴 산출물과 지금 확인용·운영 이미지다. */
    fun imagesOf(app: App): List<String> {
        val published =
            jdbc.queryForList(
                "SELECT image_name FROM publish_request WHERE app_id = ?",
                String::class.java,
                checkNotNull(app.id),
            )
        return published.filterNotNull() + listOfNotNull(app.developImageName, app.deployImageName)
    }

    /**
     * ECR 저장소는 apps/<도메인>-<앱 ID> 형식만 삭제한다. 기록된 [images]의 저장소와, 레지스트리가 ECR이면 같은 앱 ID로 끝나는 저장소를 찾아 지운다.
     * 이 앱이 아닌 앱 가운데 폐기되지 않았거나 복구할 수 있는 앱이 같은 저장소의 이미지를 쓰면 보존한다. 이미 없는 저장소는 건너뛴다.
     * ECR이 아닌 산출물(로컬 Harbor)은 건너뛴다.
     */
    fun removeImages(
        appId: Long,
        images: List<String>,
    ) {
        require(appId > 0)
        val recorded =
            images
                .distinct()
                .mapNotNull { image ->
                    if (!image.contains(".dkr.ecr.")) return@mapNotNull null
                    val matched = ECR_REFERENCE.matchEntire(image) ?: error("앱 ECR 참조 형식이 올바르지 않습니다")
                    val (account, region, repository) = matched.destructured
                    require(region == properties.region && repository.substringAfterLast('/').endsWith("-$appId")) { "다른 앱의 이미지 저장소입니다" }
                    account to repository
                }.distinct()
        val discovered =
            if (Regex("[0-9]{12}\\.dkr\\.ecr\\.[a-z0-9-]+\\.amazonaws\\.com").matches(registry)) {
                ecr
                    .describeRepositoriesPaginator { it.registryId(registry.substringBefore('.')) }
                    .flatMap { it.repositories() }
                    .filter { it.repositoryName().startsWith("apps/") && it.repositoryName().substringAfterLast('/').endsWith("-$appId") }
                    .map { it.registryId() to it.repositoryName() }
            } else {
                emptyList()
            }
        val repositories = (recorded + discovered).distinct()
        repositories.forEach { (account, repository) ->
            val prefix = "$account.dkr.ecr.${properties.region}.amazonaws.com/$repository"
            val referenced =
                jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM app WHERE app_id <> ? AND (status <> 'DISPOSED' OR ops_app_restorable(app_id)) " +
                        "AND (develop_image_name LIKE ? OR deploy_image_name LIKE ?))",
                    Boolean::class.java,
                    appId,
                    "$prefix@%",
                    "$prefix@%",
                ) == true
            if (!referenced) {
                try {
                    ecr.deleteRepository { it.registryId(account).repositoryName(repository).force(true) }
                    log.info("앱 이미지 저장소를 지웠습니다. appId={} repository={}", appId, repository)
                } catch (_: RepositoryNotFoundException) {
                    // 앞선 시도가 이미 삭제했습니다.
                }
            }
        }
    }

    /** 정적 파일과 썸네일은 이전 객체 버전·삭제 마커까지 앱 전용 접두사에서만 지운다. */
    fun removeFiles(
        appId: Long,
        jobName: String,
    ) {
        require(appId > 0 && Regex("[a-z0-9-]+-$appId").matches(jobName))
        if (staticFiles.isEnabled) {
            S3StaticFileStore.createClient(staticFiles).use {
                deleteVersions("$jobName/", it, staticFiles.bucket)
            }
        }
        if (guides.bucket.isNotBlank()) {
            S3RuleStore.createClient(guides).use {
                deleteVersions("thumbnails/$appId/", it, guides.bucket)
            }
        }
    }

    private fun deleteVersions(
        prefix: String,
        client: S3Client = s3,
        bucket: String = properties.backup.bucket,
    ) {
        val pages = client.listObjectVersionsPaginator { it.bucket(bucket).prefix(prefix) }
        pages.forEach { page ->
            val keys =
                page.versions().map {
                    ObjectIdentifier
                        .builder()
                        .key(it.key())
                        .versionId(it.versionId())
                        .build()
                } +
                    page.deleteMarkers().map {
                        ObjectIdentifier
                            .builder()
                            .key(it.key())
                            .versionId(it.versionId())
                            .build()
                    }
            keys.chunked(1000).forEach { batch ->
                val deleted = client.deleteObjects { it.bucket(bucket).delete(Delete.builder().objects(batch).build()) }
                check(deleted.errors().isEmpty()) { "앱 백업 일부를 삭제하지 못했습니다" }
            }
        }
    }

    private companion object {
        val log: Logger = LoggerFactory.getLogger(AppPurgeResources::class.java)
        val ECR_REFERENCE =
            Regex("^([0-9]{12})\\.dkr\\.ecr\\.([a-z0-9-]+)\\.amazonaws\\.com/(apps/[a-z0-9-]+)(?:@sha256:[a-f0-9]{64}|:[A-Za-z0-9_.-]+)$")
    }
}
