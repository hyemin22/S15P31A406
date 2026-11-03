package kr.co.gscode.deployment.releasetag

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import software.amazon.awssdk.services.ecr.EcrClient
import software.amazon.awssdk.services.ecr.model.BatchGetImageRequest
import software.amazon.awssdk.services.ecr.model.BatchGetImageResponse
import software.amazon.awssdk.services.ecr.model.EcrException
import software.amazon.awssdk.services.ecr.model.Image
import software.amazon.awssdk.services.ecr.model.ImageAlreadyExistsException
import software.amazon.awssdk.services.ecr.model.ImageFailure
import software.amazon.awssdk.services.ecr.model.ImageFailureCode
import software.amazon.awssdk.services.ecr.model.ImageIdentifier
import software.amazon.awssdk.services.ecr.model.PutImageRequest
import software.amazon.awssdk.services.ecr.model.PutImageResponse
import software.amazon.awssdk.services.ecr.model.RepositoryNotFoundException
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** ECR에 공개 승인 태그를 붙이는 규칙(S15P31A406-445)을 가짜 ECR 클라이언트로 확인합니다. */
class EcrReleaseImageTaggerTest {
    private val ecr = FakeEcr()
    private val regions = mutableListOf<String>()
    private val tagger =
        EcrReleaseImageTagger { region ->
            regions += region
            ecr
        }

    @Test
    fun `ECR digest 참조가 아니면 ECR을 부르지 않고 건너뛴다`() {
        listOf(
            "harbor.local.gscode.kr/apps/oil-stock-1@sha256:$DIGEST_HEX",
            "registry.example.com/apps/oil-stock-1@sha256:$DIGEST_HEX",
            "$ACCOUNT.dkr.ecr.us-east-2.amazonaws.com/apps/oil-stock-1:1.0.0",
            "gscode/oil-stock:1.0.0",
        ).forEach { assertEquals(ReleaseTagOutcome.SKIPPED, tagger.tag(7, it, apply = true), it) }
        assertTrue(regions.isEmpty())
        assertTrue(ecr.gets.isEmpty())
    }

    @Test
    fun `태그가 없으면 같은 manifest와 digest로 release-공개요청ID 태그를 붙인다`() {
        ecr.images[DIGEST] = image()

        assertEquals(ReleaseTagOutcome.TAGGED, tagger.tag(7, IMAGE, apply = true))

        assertEquals(listOf("us-east-2"), regions.distinct())
        val put = ecr.puts.single()
        assertEquals(ACCOUNT, put.registryId())
        assertEquals("apps/oil-stock-1", put.repositoryName())
        assertEquals("release-7", put.imageTag())
        assertEquals(DIGEST, put.imageDigest(), "다른 이미지가 생기지 않게 digest를 함께 넘깁니다.")
        assertEquals(MANIFEST, put.imageManifest())
        assertEquals(INDEX_TYPE, put.imageManifestMediaType())
        // 저장한 manifest를 바꾸지 않고 받도록 멀티 아키텍처 목록·OCI 형식을 모두 받습니다.
        ecr.gets.forEach {
            assertEquals(ACCOUNT, it.registryId())
            assertTrue(INDEX_TYPE in it.acceptedMediaTypes())
            assertTrue("application/vnd.docker.distribution.manifest.v2+json" in it.acceptedMediaTypes())
        }
    }

    @Test
    fun `미리보기는 붙일 수 있는지만 보고 붙이지 않는다`() {
        ecr.images[DIGEST] = image()

        assertEquals(ReleaseTagOutcome.WOULD_TAG, tagger.tag(7, IMAGE, apply = false))
        assertTrue(ecr.puts.isEmpty())
    }

    @Test
    fun `같은 이미지에 이미 그 태그가 있으면 성공으로 보고 다시 붙이지 않는다`() {
        ecr.images[DIGEST] = image()
        ecr.tags["release-7"] = DIGEST

        assertEquals(ReleaseTagOutcome.ALREADY_TAGGED, tagger.tag(7, IMAGE, apply = true))
        assertEquals(ReleaseTagOutcome.ALREADY_TAGGED, tagger.tag(7, IMAGE, apply = false))
        assertTrue(ecr.puts.isEmpty())
    }

    @Test
    fun `그사이 다른 쪽이 같은 태그를 붙였으면 성공으로 본다`() {
        ecr.images[DIGEST] = image()
        ecr.putError = ImageAlreadyExistsException.builder().message("exists").build()

        assertEquals(ReleaseTagOutcome.ALREADY_TAGGED, tagger.tag(7, IMAGE, apply = true))
    }

    @Test
    fun `같은 태그가 다른 이미지에 있으면 실패로 알린다`() {
        ecr.images[DIGEST] = image()
        ecr.tags["release-7"] = "sha256:" + "b".repeat(64)

        assertThrows<IllegalStateException> { tagger.tag(7, IMAGE, apply = true) }
        assertTrue(ecr.puts.isEmpty())
    }

    @Test
    fun `이미지가 이미 지워졌으면 이미지 없음, 저장소가 없으면 저장소 없음이다`() {
        assertEquals(ReleaseTagOutcome.IMAGE_NOT_FOUND, tagger.tag(7, IMAGE, apply = true))

        ecr.getError = RepositoryNotFoundException.builder().message("no repository").build()
        assertEquals(ReleaseTagOutcome.REPOSITORY_NOT_FOUND, tagger.tag(7, IMAGE, apply = true))
        assertTrue(ecr.puts.isEmpty())
    }

    @Test
    fun `권한 오류 같은 그 밖의 실패는 예외로 올린다`() {
        ecr.images[DIGEST] = image()
        ecr.failure = ImageFailureCode.KMS_ERROR
        assertThrows<IllegalStateException> { tagger.tag(7, IMAGE, apply = true) }

        ecr.failure = null
        ecr.putError =
            EcrException
                .builder()
                .message("AccessDenied")
                .statusCode(400)
                .build()
        assertThrows<EcrException> { tagger.tag(7, IMAGE, apply = true) }
    }

    private fun image(): Image =
        Image
            .builder()
            .registryId(ACCOUNT)
            .repositoryName("apps/oil-stock-1")
            .imageId(ImageIdentifier.builder().imageDigest(DIGEST).build())
            .imageManifest(MANIFEST)
            .imageManifestMediaType(INDEX_TYPE)
            .build()

    /** digest·태그로 이미지를 찾고 태그 붙이기 요청을 모읍니다. */
    private class FakeEcr : EcrClient {
        val images = mutableMapOf<String, Image>()
        val tags = mutableMapOf<String, String>()
        val gets = mutableListOf<BatchGetImageRequest>()
        val puts = mutableListOf<PutImageRequest>()
        var getError: RuntimeException? = null
        var putError: RuntimeException? = null
        var failure: ImageFailureCode? = null

        override fun batchGetImage(request: BatchGetImageRequest): BatchGetImageResponse {
            gets += request
            getError?.let { throw it }
            val id = request.imageIds().single()
            failure?.let { return notFound(id, it) }
            val found =
                if (id.imageTag() != null) {
                    tags[id.imageTag()]?.let { images[it] ?: Image.builder().build() }?.toBuilder()?.imageId(
                        ImageIdentifier
                            .builder()
                            .imageDigest(tags[id.imageTag()])
                            .imageTag(id.imageTag())
                            .build(),
                    )
                } else {
                    images[id.imageDigest()]?.toBuilder()
                }
            return found?.let { BatchGetImageResponse.builder().images(it.build()).build() }
                ?: notFound(id, ImageFailureCode.IMAGE_NOT_FOUND)
        }

        private fun notFound(
            id: ImageIdentifier,
            code: ImageFailureCode,
        ): BatchGetImageResponse =
            BatchGetImageResponse
                .builder()
                .failures(
                    ImageFailure
                        .builder()
                        .imageId(id)
                        .failureCode(code)
                        .build(),
                ).build()

        override fun putImage(request: PutImageRequest): PutImageResponse {
            putError?.let { throw it }
            puts += request
            return PutImageResponse.builder().build()
        }

        override fun serviceName(): String = "ecr"

        override fun close() = Unit
    }

    private companion object {
        const val ACCOUNT = "123456789012"
        val DIGEST_HEX = "a".repeat(64)
        val DIGEST = "sha256:$DIGEST_HEX"
        val IMAGE = "$ACCOUNT.dkr.ecr.us-east-2.amazonaws.com/apps/oil-stock-1@$DIGEST"
        const val INDEX_TYPE = "application/vnd.oci.image.index.v1+json"
        const val MANIFEST = """{"schemaVersion":2,"mediaType":"application/vnd.oci.image.index.v1+json","manifests":[]}"""
    }
}
