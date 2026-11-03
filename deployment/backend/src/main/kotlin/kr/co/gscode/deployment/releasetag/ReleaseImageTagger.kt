package kr.co.gscode.deployment.releasetag

import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.ecr.EcrClient
import software.amazon.awssdk.services.ecr.model.BatchGetImageResponse
import software.amazon.awssdk.services.ecr.model.ImageAlreadyExistsException
import software.amazon.awssdk.services.ecr.model.ImageFailureCode
import software.amazon.awssdk.services.ecr.model.ImageIdentifier
import software.amazon.awssdk.services.ecr.model.ImageTagAlreadyExistsException
import software.amazon.awssdk.services.ecr.model.RepositoryNotFoundException
import java.util.concurrent.ConcurrentHashMap

/** 공개 승인한 산출물에 `release-{공개 요청 ID}` 태그를 붙인 결과입니다. 그 밖의 실패는 예외로 알립니다. */
enum class ReleaseTagOutcome(
    val label: String,
) {
    /** ECR digest 참조가 아니어서(로컬 Harbor 등) 아무것도 하지 않았습니다. */
    SKIPPED("ECR 아님, 건너뜀"),

    /** 이미 같은 이미지에 그 태그가 있습니다. */
    ALREADY_TAGGED("이미 태그 있음"),

    /** 미리보기: 태그를 붙일 수 있습니다. */
    WOULD_TAG("태그 붙일 예정"),

    /** 태그를 붙였습니다. */
    TAGGED("태그 붙임"),

    /** 저장소에 그 digest 이미지가 없습니다(이미 지워짐). 이 버전으로는 롤백할 수 없습니다. */
    IMAGE_NOT_FOUND("이미지 없음"),

    /** 저장소가 없습니다(폐기한 앱). */
    REPOSITORY_NOT_FOUND("저장소 없음"),
}

/** 산출물에 공개 승인 태그를 붙입니다. 테스트는 가짜로 바꿉니다. */
fun interface ReleaseImageTagger {
    /** [apply]가 false면 확인만 하고 붙이지 않습니다(미리보기). */
    fun tag(
        publishRequestId: Long,
        imageName: String,
        apply: Boolean,
    ): ReleaseTagOutcome
}

/**
 * ECR 산출물(`<계정>.dkr.ecr.<리전>.amazonaws.com/apps/...@sha256:...`)에 `release-{공개 요청 ID}` 태그를 하나 더 붙입니다([ADR 0014](docs/wiki/02-architecture/adr/0014-gitops-deploy-repo-argocd.md) 흐름 5).
 * ECR 수명 주기 정책은 `release-`로 시작하는 태그가 붙은 이미지를 지우지 않으므로, 개발 배포가 30번을 넘어도 롤백(DEP-12·13)할 버전이 남습니다.
 *
 * 다시 빌드하지 않고 같은 manifest를 태그만 달리해 올립니다(`BatchGetImage` → `PutImage`). `PutImage`에 digest를 함께 넘겨 다른 이미지가 생기지 않게 합니다.
 * 같은 태그가 이미 같은 이미지에 있으면 성공으로 봅니다(재시도·같은 산출물 재승인). 다른 이미지에 있으면 예외입니다.
 * 권한은 배포 플랫폼 Pod Identity 역할의 앱 저장소 `ecr:BatchGetImage`·`ecr:PutImage`입니다(`infra/terraform/platform/app-db.tf`).
 */
class EcrReleaseImageTagger(
    private val clientFor: (String) -> EcrClient = defaultClients(),
) : ReleaseImageTagger {
    override fun tag(
        publishRequestId: Long,
        imageName: String,
        apply: Boolean,
    ): ReleaseTagOutcome {
        val reference = parse(imageName) ?: return ReleaseTagOutcome.SKIPPED
        val ecr = clientFor(reference.region)
        val tag = tagOf(publishRequestId)
        try {
            val tagged = get(ecr, reference, ImageIdentifier.builder().imageTag(tag).build())
            tagged.images().firstOrNull()?.let {
                check(it.imageId().imageDigest() == reference.digest) {
                    "$tag 태그가 다른 이미지(${it.imageId().imageDigest()})에 붙어 있습니다. image=$imageName"
                }
                return ReleaseTagOutcome.ALREADY_TAGGED
            }
            requireOnlyNotFound(tagged, imageName)

            val found = get(ecr, reference, ImageIdentifier.builder().imageDigest(reference.digest).build())
            val image = found.images().firstOrNull()
            if (image == null) {
                requireOnlyNotFound(found, imageName)
                return ReleaseTagOutcome.IMAGE_NOT_FOUND
            }
            if (!apply) return ReleaseTagOutcome.WOULD_TAG

            ecr.putImage {
                it
                    .registryId(reference.account)
                    .repositoryName(reference.repository)
                    .imageManifest(image.imageManifest())
                    .imageManifestMediaType(image.imageManifestMediaType())
                    .imageDigest(reference.digest)
                    .imageTag(tag)
            }
            return ReleaseTagOutcome.TAGGED
        } catch (_: RepositoryNotFoundException) {
            return ReleaseTagOutcome.REPOSITORY_NOT_FOUND
        } catch (_: ImageAlreadyExistsException) {
            // 그사이 같은 태그가 같은 이미지에 붙었습니다.
            return ReleaseTagOutcome.ALREADY_TAGGED
        } catch (_: ImageTagAlreadyExistsException) {
            // IMMUTABLE 저장소에서 그사이 같은 태그가 붙었습니다. 공개 요청 ID마다 이미지는 하나이므로 같은 이미지입니다.
            return ReleaseTagOutcome.ALREADY_TAGGED
        }
    }

    private fun get(
        ecr: EcrClient,
        reference: EcrReference,
        id: ImageIdentifier,
    ): BatchGetImageResponse =
        ecr.batchGetImage {
            it
                .registryId(reference.account)
                .repositoryName(reference.repository)
                .imageIds(id)
                .acceptedMediaTypes(MEDIA_TYPES)
        }

    /** 「없음」 말고 다른 실패(권한·형식 등)는 예외로 올립니다. */
    private fun requireOnlyNotFound(
        response: BatchGetImageResponse,
        imageName: String,
    ) {
        val other = response.failures().filter { it.failureCode() !in NOT_FOUND }
        check(other.isEmpty()) {
            "ECR 이미지를 읽지 못했습니다. image=$imageName failures=${other.joinToString { "${it.failureCode()}: ${it.failureReason()}" }}"
        }
    }

    /** ECR digest 참조의 계정·리전·저장소·digest입니다. */
    data class EcrReference(
        val account: String,
        val region: String,
        val repository: String,
        val digest: String,
    )

    companion object {
        private const val TAG_PREFIX = "release-"

        /** 앱 산출물은 `apps/` 아래 저장소에 digest로 고정합니다. 그 밖(태그 참조, 다른 레지스트리)은 건너뜁니다. */
        private val ECR_REFERENCE =
            Regex("^([0-9]{12})\\.dkr\\.ecr\\.([a-z0-9-]+)\\.amazonaws\\.com/(apps/[a-z0-9._/-]+)@(sha256:[a-f0-9]{64})$")

        /** 저장한 manifest를 바꾸지 않고 그대로 받도록 앱 산출물이 쓰는 형식을 모두 받습니다(단일 이미지, 멀티 아키텍처 목록, OCI). */
        private val MEDIA_TYPES =
            listOf(
                "application/vnd.oci.image.manifest.v1+json",
                "application/vnd.oci.image.index.v1+json",
                "application/vnd.docker.distribution.manifest.v2+json",
                "application/vnd.docker.distribution.manifest.list.v2+json",
            )

        private val NOT_FOUND = setOf(ImageFailureCode.IMAGE_NOT_FOUND, ImageFailureCode.IMAGE_TAG_DOES_NOT_MATCH_DIGEST)

        fun tagOf(publishRequestId: Long): String = "$TAG_PREFIX$publishRequestId"

        fun parse(imageName: String): EcrReference? =
            ECR_REFERENCE.matchEntire(imageName)?.destructured?.let { (account, region, repository, digest) ->
                EcrReference(account, region, repository, digest)
            }

        /** 리전마다 클라이언트를 처음 쓸 때 하나 만듭니다. 자격 증명은 기본 체인(운영 Pod Identity)입니다. */
        fun defaultClients(): (String) -> EcrClient {
            val clients = ConcurrentHashMap<String, EcrClient>()
            return { region -> clients.computeIfAbsent(region) { EcrClient.builder().region(Region.of(it)).build() } }
        }
    }
}
