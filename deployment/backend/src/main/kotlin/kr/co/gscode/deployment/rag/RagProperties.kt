package kr.co.gscode.deployment.rag

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** 거버넌스 RAG(공개 요청 보안 검사, ADR 0044·0047·0048) 설정입니다. */
@ConfigurationProperties("gscode.rag")
data class RagProperties(
    /** 끄면 모델을 올리지 않고, RAG-01은 ERR-RAG-03(503)으로 답하며, 공개 요청(DEP-02)은 보안 검사 없이 받습니다(`ragResult`는 null). */
    val enabled: Boolean = false,
    /** multilingual-e5-small 모델 파일(`model_quantized.onnx`, `tokenizer.json`)이 있는 폴더입니다. 이미지에는 `/app/models/e5-small`에 들어 있습니다. */
    val modelDir: String = "/app/models/e5-small",
    /** ONNX Runtime이 임베딩 한 번에 쓰는 스레드 수입니다. */
    val intraOpThreads: Int = 2,
    /** 이보다 유사도가 낮은 정책 조각은 버립니다. */
    val similarityThreshold: Double = 0.80,
    /** 관심사 질의 하나에서 가져오는 조각 수입니다. */
    val topK: Int = 5,
    /** 기능 하나에 판정 LLM으로 넘기는 조각 수의 상한입니다. */
    val maxChunksPerFeature: Int = 8,
    /**
     * 추출·검색·판정 전체의 제한 시간입니다. 넘기면 판정하지 못한 것으로 보고 공개 요청을 ERR-RAG-06으로 거절합니다.
     * 검사는 공개 요청 응답 안에서 끝나므로, 로드 밸런서(ALB)의 유휴 제한 시간(기본 60초)보다 짧게 둡니다.
     */
    val reviewTimeout: Duration = Duration.ofSeconds(50),
    val llm: Llm = Llm(),
) {
    /**
     * 판정 LLM(OpenAI 호환 Chat Completions API, ADR 0048)입니다. [model]이 비어 있으면 LLM을 연결하지 않고, 공개 요청은 모두 ERR-RAG-06으로 거절됩니다.
     * 기본 주소는 Ollama 클라우드이므로 모델 이름과 key만 넣으면 됩니다.
     */
    data class Llm(
        /** `/chat/completions` 앞까지의 주소입니다. 로컬 Ollama는 `http://localhost:11434/v1`입니다. */
        val baseUrl: String = "https://ollama.com/v1",
        /** API 호출에 쓰는 모델 이름입니다. 예: `gemma4:31b`. */
        val model: String = "",
        /** Bearer 토큰으로 보낼 key입니다. 비어 있으면 보내지 않습니다(로컬 Ollama). */
        val apiKey: String = "",
        /** LLM 호출 한 번의 제한 시간입니다. 검사 한 번에 추출·판정 두 번 부르며, 전체는 [reviewTimeout]을 넘지 않습니다. */
        val requestTimeout: Duration = Duration.ofSeconds(45),
    ) {
        val configured: Boolean get() = model.isNotBlank()

        /** key가 로그에 남지 않게 가립니다. */
        override fun toString() =
            "Llm(baseUrl=$baseUrl, model=$model, apiKey=${if (apiKey.isBlank()) "없음" else "****"}, requestTimeout=$requestTimeout)"
    }
}
