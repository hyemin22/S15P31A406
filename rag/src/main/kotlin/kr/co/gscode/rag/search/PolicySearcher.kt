package kr.co.gscode.rag.search

import kr.co.gscode.rag.embedding.RagEmbedder
import kr.co.gscode.rag.review.Concern
import kr.co.gscode.rag.store.PolicyChunk
import kr.co.gscode.rag.store.RagRepository

/** 기능의 관심사로 정책 조각을 찾습니다. 검토 로직은 이 인터페이스로 검색을 부르므로 모델 없이 테스트할 수 있습니다. */
fun interface PolicyLookup {
    fun find(concerns: List<Concern>): List<PolicyChunk>
}

/**
 * 관심사 하나마다 질의 하나를 임베딩해 pgvector에서 찾습니다(ADR 0044 결정 3).
 *
 * 1. 질의는 `"{관심사 이름} {사실 문장}"`입니다. 주제가 섞인 긴 문장보다 주제 하나짜리 질의가 잘 맞습니다.
 * 2. 질의마다 상위 [topK]개를 가져와 유사도 [threshold] 미만을 버립니다.
 * 3. 기능 하나의 결과를 합쳐 같은 청크는 가장 높은 유사도 하나만 남기고, 높은 순으로 [maxPerFeature]개까지 돌려줍니다.
 */
class PolicySearcher(
    private val embedder: RagEmbedder,
    private val repository: RagRepository,
    private val threshold: Double = 0.80,
    private val topK: Int = 5,
    private val maxPerFeature: Int = 8,
) : PolicyLookup {
    override fun find(concerns: List<Concern>): List<PolicyChunk> =
        concerns
            .flatMap { search("${it.topic.label} ${it.statement}") }
            .groupBy { it.chunkId }
            .map { (_, hits) -> hits.maxBy { it.score } }
            .sortedWith(compareByDescending<PolicyChunk> { it.score }.thenBy { it.chunkId })
            .take(maxPerFeature)

    /** 질의 하나에서 임계값을 넘는 결과입니다. */
    fun search(query: String): List<PolicyChunk> = searchUnfiltered(query, topK).filter { it.score >= threshold }

    /** 임계값을 적용하지 않은 결과입니다. 관리자 검색(RAG-01)이 임계값을 정할 때 씁니다. */
    fun searchUnfiltered(
        query: String,
        limit: Int,
    ): List<PolicyChunk> = repository.searchSimilar(embedder.embedQuery(query), limit)

    val similarityThreshold: Double get() = threshold
}
