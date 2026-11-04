package kr.co.gscode.deployment.appdb

import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.deployment.staticfile.StaticFileProperties
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.JdbcTemplate
import software.amazon.awssdk.services.ecr.EcrClient
import software.amazon.awssdk.services.ecr.model.BatchGetImageRequest
import software.amazon.awssdk.services.ecr.model.BatchGetImageResponse
import software.amazon.awssdk.services.ecr.model.Image
import software.amazon.awssdk.services.ecr.model.ImageFailure
import software.amazon.awssdk.services.ecr.model.ImageFailureCode
import software.amazon.awssdk.services.ecr.model.ImageIdentifier
import software.amazon.awssdk.services.ecr.model.PutImageRequest
import software.amazon.awssdk.services.ecr.model.PutImageResponse
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 중단 이미지 보호(protect)가 ECR digest 조회 결과를 판단하는 규칙을 가짜 ECR로 확인한다. */
class AppPurgeResourcesTest {
    private val fake = FakeEcr()
    private val purge =
        object : AppPurgeResources(
            AppDbProperties(),
            JdbcTemplate(),
            JsonMapper.builder().build(),
            StaticFileProperties(),
            RuleStorageProperties(),
            "",
        ) {
            override val ecr: EcrClient = fake
        }

    @Test
    fun `태그가 둘인 digest는 이미지가 두 건 와도 첫 manifest로 보호 태그를 붙인다`() {
        fake.response = images(image(DIGEST, "dev-3"), image(DIGEST, "release-7"))

        purge.protect(APP_ID, listOf(IMAGE))

        val put = fake.puts.single()
        assertEquals(ACCOUNT, put.registryId())
        assertEquals(REPOSITORY, put.repositoryName())
        assertEquals(MANIFEST, put.imageManifest())
        assertEquals(MEDIA_TYPE, put.imageManifestMediaType())
        assertEquals("release-stopped-$DIGEST_HEX", put.imageTag())
        assertEquals(
            DIGEST,
            fake.gets
                .single()
                .imageIds()
                .single()
                .imageDigest(),
        )
    }

    @Test
    fun `조회 실패가 있거나 결과가 없거나 digest가 다르면 보호하지 않고 실패한다`() {
        val failure =
            ImageFailure
                .builder()
                .imageId(ImageIdentifier.builder().imageDigest(DIGEST).build())
                .failureCode(ImageFailureCode.IMAGE_NOT_FOUND)
                .build()
        listOf(
            BatchGetImageResponse
                .builder()
                .images(image(DIGEST, "dev-3"))
                .failures(failure)
                .build(),
            images(),
            images(image(DIGEST, "dev-3"), image("sha256:${"b".repeat(64)}", "release-7")),
        ).forEach { response ->
            fake.response = response
            val error = assertFailsWith<IllegalStateException> { purge.protect(APP_ID, listOf(IMAGE)) }
            assertEquals("복구할 ECR 이미지를 확인하지 못했습니다", error.message)
        }
        assertTrue(fake.puts.isEmpty())
    }

    private fun images(vararg images: Image): BatchGetImageResponse = BatchGetImageResponse.builder().images(*images).build()

    private fun image(
        digest: String,
        tag: String,
    ): Image =
        Image
            .builder()
            .imageId(
                ImageIdentifier
                    .builder()
                    .imageDigest(digest)
                    .imageTag(tag)
                    .build(),
            ).imageManifest(MANIFEST)
            .imageManifestMediaType(MEDIA_TYPE)
            .build()

    /** 정해 둔 조회 결과를 돌려주고 태그 붙이기 요청을 모은다. */
    private class FakeEcr : EcrClient {
        var response: BatchGetImageResponse = BatchGetImageResponse.builder().build()
        val gets = mutableListOf<BatchGetImageRequest>()
        val puts = mutableListOf<PutImageRequest>()

        override fun batchGetImage(request: BatchGetImageRequest): BatchGetImageResponse {
            gets += request
            return response
        }

        override fun putImage(request: PutImageRequest): PutImageResponse {
            puts += request
            return PutImageResponse.builder().build()
        }

        override fun serviceName(): String = "ecr"

        override fun close() = Unit
    }

    private companion object {
        const val APP_ID = 9L
        const val ACCOUNT = "123456789012"
        const val REPOSITORY = "apps/bamboo-forest-9"
        val DIGEST_HEX = "a".repeat(64)
        val DIGEST = "sha256:$DIGEST_HEX"
        val IMAGE = "$ACCOUNT.dkr.ecr.us-east-2.amazonaws.com/$REPOSITORY@$DIGEST"
        const val MANIFEST = """{"schemaVersion":2}"""
        const val MEDIA_TYPE = "application/vnd.oci.image.index.v1+json"
    }
}
