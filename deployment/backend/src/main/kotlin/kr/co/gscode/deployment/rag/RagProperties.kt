package kr.co.gscode.deployment.rag

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** 거버넌스 RAG(기획서 보안 검토, ADR 0044) 설정입니다. */
@ConfigurationProperties("gscode.rag")
data class RagProperties(
    /** 끄면 모델을 올리지 않고, RAG-01·05·06은 ERR-RAG-03(503)으로 답하며, PROJ-04는 보안 검토를 확인하지 않습니다. */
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
    /** 추출·검색·판정 전체의 제한 시간입니다. 넘기면 LLM을 쓰지 못한 것으로 보고 NEEDS_REVIEW로 저장합니다. */
    val reviewTimeout: Duration = Duration.ofSeconds(60),
    /**
     * 켜면 PROJ-04가 `planReviewId` 없이 온 요청을 ERR-RAG-07로 거절합니다. 포털의 프로젝트 생성과 gscode-plan(S15P31A406-446)이
     * 검토 ID를 넘기기 전에는 끕니다. 꺼져 있어도 `planReviewId`를 보내면 확인합니다.
     */
    val planReviewRequired: Boolean = false,
)
