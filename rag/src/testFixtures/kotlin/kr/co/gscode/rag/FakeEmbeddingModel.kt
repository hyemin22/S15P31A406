package kr.co.gscode.rag

import org.springframework.ai.document.Document
import org.springframework.ai.embedding.Embedding
import org.springframework.ai.embedding.EmbeddingModel
import org.springframework.ai.embedding.EmbeddingRequest
import org.springframework.ai.embedding.EmbeddingResponse
import kotlin.math.sqrt

/**
 * 모델 파일 없이 테스트에서 쓰는 결정적 임베딩입니다. 글자 두 개씩(bigram)을 384칸에 해시해 세고 L2 정규화합니다.
 * 같은 낱말이 많이 겹칠수록 코사인 유사도가 높아지므로 검색 순서를 검사할 수 있습니다. 의미는 이해하지 못합니다.
 * e5의 `query: `·`passage: ` 접두어는 무시합니다.
 */
class FakeEmbeddingModel : EmbeddingModel {
    override fun call(request: EmbeddingRequest): EmbeddingResponse =
        EmbeddingResponse(request.instructions.mapIndexed { index, text -> Embedding(vectorOf(text), index) })

    override fun embed(document: Document): FloatArray = vectorOf(document.text.orEmpty())

    override fun dimensions(): Int = DIMENSIONS

    companion object {
        const val DIMENSIONS = 384

        fun vectorOf(text: String): FloatArray {
            val clean =
                text
                    .removePrefix("query: ")
                    .removePrefix("passage: ")
                    .lowercase()
                    .filterNot { it.isWhitespace() }
            val vector = FloatArray(DIMENSIONS)
            clean.windowed(2).forEach { vector[Math.floorMod(it.hashCode(), DIMENSIONS)] += 1f }
            val length = sqrt(vector.fold(0.0) { sum, value -> sum + value * value }).toFloat()
            return if (length == 0f) vector else FloatArray(DIMENSIONS) { vector[it] / length }
        }
    }
}
