package kr.co.gscode.rag.embedding

import org.springframework.ai.embedding.EmbeddingModel

/**
 * 질의와 문서 청크를 임베딩합니다. 모델마다 다른 규칙(e5의 `query: `·`passage: ` 접두어)을 이 클래스에만 둡니다.
 * 모델을 바꾸면 [modelName]과 접두어를 함께 바꾸고, 차원이 다르면 `rag_chunk.embedding` 컬럼도 바꿉니다(ADR 0044).
 */
class RagEmbedder(
    private val model: EmbeddingModel,
    /** `rag_chunk.metadata`의 `embeddingModel`에 남기는 이름입니다. */
    val modelName: String,
    private val queryPrefix: String = "query: ",
    private val passagePrefix: String = "passage: ",
) {
    fun embedQuery(text: String): FloatArray = model.embed(queryPrefix + text)

    fun embedPassages(texts: List<String>): List<FloatArray> = texts.map { model.embed(passagePrefix + it) }

    companion object {
        fun e5(model: EmbeddingModel) = RagEmbedder(model, E5EmbeddingModel.NAME)
    }
}
