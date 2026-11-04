package kr.co.gscode.rag.embedding

import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.springframework.ai.document.Document
import org.springframework.ai.embedding.Embedding
import org.springframework.ai.embedding.EmbeddingModel
import org.springframework.ai.embedding.EmbeddingRequest
import org.springframework.ai.embedding.EmbeddingResponse
import java.nio.LongBuffer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.sqrt

/**
 * multilingual-e5-small(ONNX int8)을 이 프로세스 안에서 실행하는 Spring AI [EmbeddingModel]입니다(ADR 0044).
 *
 * 문장 하나를 벡터로 만드는 과정은 다음과 같습니다.
 * 1. 토큰화: HuggingFace 토크나이저가 문장을 토큰 ID와 attention mask로 바꿉니다(최대 512토큰, 넘으면 자름).
 * 2. 모델 실행: ONNX Runtime이 토큰마다 384차원 벡터를 냅니다.
 * 3. 평균 풀링: mask가 1인 토큰의 벡터를 칸마다 평균 냅니다.
 * 4. L2 정규화: 길이를 1로 맞춰, 두 벡터의 내적이 코사인 유사도가 되게 합니다.
 *
 * Spring AI의 TransformersEmbeddingModel은 3·4단계를 DJL PyTorch 엔진으로 계산해 실행 중에 PyTorch를 내려받으므로 쓰지 않습니다.
 * e5의 `query: `·`passage: ` 접두어는 이 클래스가 붙이지 않고 [RagEmbedder]가 붙입니다.
 */
class E5EmbeddingModel(
    modelDir: Path,
    intraOpThreads: Int = 2,
) : EmbeddingModel,
    AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val tokenizer: HuggingFaceTokenizer

    init {
        val model = modelDir.resolve(MODEL_FILE)
        val tokenizerFile = modelDir.resolve(TOKENIZER_FILE)
        check(Files.isRegularFile(model) && Files.isRegularFile(tokenizerFile)) {
            "임베딩 모델 파일이 없습니다: $model, $tokenizerFile (./gradlew :rag:downloadE5Model)"
        }
        session =
            environment.createSession(
                model.toString(),
                OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(intraOpThreads)
                    // 요청마다 길이가 다른 입력이 들어오므로 메모리 패턴·CPU arena를 끄고 메모리를 바로 돌려줍니다.
                    setMemoryPatternOptimization(false)
                    setCPUArenaAllocator(false)
                },
            )
        tokenizer = HuggingFaceTokenizer.newInstance(tokenizerFile, mapOf("maxLength" to MAX_TOKENS.toString(), "truncation" to "true"))
    }

    override fun call(request: EmbeddingRequest): EmbeddingResponse =
        EmbeddingResponse(request.instructions.mapIndexed { index, text -> Embedding(embedOne(text), index) })

    override fun embed(document: Document): FloatArray = embedOne(document.text.orEmpty())

    override fun dimensions(): Int = DIMENSIONS

    private fun embedOne(text: String): FloatArray {
        val encoding = tokenizer.encode(text)
        val ids = encoding.ids
        val mask = encoding.attentionMask
        val shape = longArrayOf(1, ids.size.toLong())
        val inputs = mutableMapOf<String, OnnxTensor>()
        try {
            inputs["input_ids"] = OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), shape)
            inputs["attention_mask"] = OnnxTensor.createTensor(environment, LongBuffer.wrap(mask), shape)
            if ("token_type_ids" in session.inputNames) {
                inputs["token_type_ids"] = OnnxTensor.createTensor(environment, LongBuffer.wrap(LongArray(ids.size)), shape)
            }
            session.run(inputs).use { result ->
                @Suppress("UNCHECKED_CAST")
                val tokens = (result.get(0).value as Array<Array<FloatArray>>)[0]
                return normalize(meanPool(tokens, mask))
            }
        } finally {
            inputs.values.forEach(OnnxTensor::close)
        }
    }

    override fun close() {
        session.close()
        tokenizer.close()
    }

    companion object {
        /** `rag_chunk.metadata`의 `embeddingModel`에 남기는 이름입니다. 바뀌면 기동할 때 모든 문서를 다시 임베딩합니다. */
        const val NAME = "multilingual-e5-small-int8"
        const val DIMENSIONS = 384
        const val MODEL_FILE = "model_quantized.onnx"
        const val TOKENIZER_FILE = "tokenizer.json"
        private const val MAX_TOKENS = 512

        /** attention mask가 1인 토큰 벡터의 칸별 평균입니다. */
        internal fun meanPool(
            tokens: Array<FloatArray>,
            mask: LongArray,
        ): FloatArray {
            val pooled = FloatArray(tokens.first().size)
            var count = 0
            tokens.forEachIndexed { i, vector ->
                if (mask[i] == 0L) return@forEachIndexed
                count++
                vector.forEachIndexed { d, value -> pooled[d] += value }
            }
            if (count > 0) pooled.indices.forEach { pooled[it] /= count }
            return pooled
        }

        /** 길이를 1로 맞춥니다. 영벡터는 그대로 둡니다. */
        internal fun normalize(vector: FloatArray): FloatArray {
            val length = sqrt(vector.fold(0.0) { sum, value -> sum + value * value }).toFloat()
            if (length == 0f) return vector
            return FloatArray(vector.size) { vector[it] / length }
        }
    }
}
