package kr.co.gscode.deployment.rag

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** 거버넌스 RAG(공개 요청 보안 검사, ADR 0044) 설정입니다. */
@ConfigurationProperties("gscode.rag")
data class RagProperties(
    /** 끄면 모델을 올리지 않고, RAG-01은 ERR-RAG-03(503)으로 답하며, 공개 요청(DEP-02)은 보안 검사 없이 받습니다. */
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
    /** 추출·검색·판정 전체의 제한 시간입니다. 넘기면 판정하지 못한 것으로 보고 공개 요청을 ERR-RAG-06으로 거절합니다. */
    val reviewTimeout: Duration = Duration.ofSeconds(60),
)
