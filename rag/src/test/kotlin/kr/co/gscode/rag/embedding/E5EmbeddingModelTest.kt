package kr.co.gscode.rag.embedding

import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class E5EmbeddingModelTest {
    @Test
    fun `평균 풀링은 mask가 1인 토큰만 평균 내고 정규화하면 길이가 1이다`() {
        val pooled =
            E5EmbeddingModel.meanPool(
                arrayOf(floatArrayOf(1f, 3f), floatArrayOf(3f, 5f), floatArrayOf(100f, 100f)),
                longArrayOf(1, 1, 0),
            )

        assertEquals(listOf(2f, 4f), pooled.toList())
        val normalized = E5EmbeddingModel.normalize(pooled)
        assertTrue(abs(normalized.fold(0.0) { sum, v -> sum + v * v } - 1.0) < 1e-6)
    }

    /** `./gradlew :rag:downloadE5Model`로 모델을 받은 뒤에만 돕니다. CI는 모델을 받지 않습니다. */
    @Test
    fun `실제 e5-small로 비슷한 질문의 문서를 더 가깝게 본다`() {
        val dir = Path.of(System.getProperty("gscode.rag.model-dir", "build/models/e5-small"))
        assumeTrue(Files.isRegularFile(dir.resolve(E5EmbeddingModel.MODEL_FILE)), "모델 파일이 없어 건너뜁니다: $dir")

        E5EmbeddingModel(dir).use { model ->
            val embedder = RagEmbedder.e5(model)
            val query = embedder.embedQuery("API 키를 소스 코드에 넣어도 되나요?")
            val (secret, lunch) = embedder.embedPassages(listOf("비밀값은 소스 코드에 넣지 않고 Parameter Store에 둡니다.", "점심 식대는 월말에 정산합니다."))

            assertEquals(E5EmbeddingModel.DIMENSIONS, query.size)
            assertEquals(E5EmbeddingModel.DIMENSIONS, model.dimensions())
            assertTrue(dot(query, secret) > dot(query, lunch))
        }
    }

    private fun dot(
        a: FloatArray,
        b: FloatArray,
    ) = a.indices.sumOf { (a[it] * b[it]).toDouble() }
}
