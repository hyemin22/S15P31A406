package kr.co.gscode.deployment.rag

import kr.co.gscode.rag.document.GovernanceDocumentLoader
import kr.co.gscode.rag.embedding.E5EmbeddingModel
import kr.co.gscode.rag.embedding.RagEmbedder
import kr.co.gscode.rag.ingest.GovernanceIngestor
import kr.co.gscode.rag.llm.OpenAiChatClient
import kr.co.gscode.rag.llm.OpenAiChatSettings
import kr.co.gscode.rag.llm.OpenAiPlanSecurityLlm
import kr.co.gscode.rag.review.PlanReviewer
import kr.co.gscode.rag.review.PlanSecurityLlm
import kr.co.gscode.rag.review.UnavailablePlanSecurityLlm
import kr.co.gscode.rag.search.PolicySearcher
import kr.co.gscode.rag.store.RagRepository
import org.slf4j.LoggerFactory
import org.springframework.ai.embedding.EmbeddingModel
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.nio.file.Path

/**
 * 거버넌스 RAG 빈입니다(ADR 0044·0048). `gscode.rag.enabled`가 켜져 있을 때만 만들어 모델을 올리고, 기동할 때 정책 문서를 DB에 맞춥니다.
 *
 * - 임베딩: 다른 [EmbeddingModel] 빈이 없으면 [E5EmbeddingModel]을 씁니다. 테스트는 가짜 임베딩 빈을 넣습니다.
 * - 판정 LLM: 다른 [PlanSecurityLlm] 빈이 없으면 `gscode.rag.llm`의 OpenAI 호환 API([OpenAiPlanSecurityLlm])를 씁니다.
 *   모델 이름이 비어 있으면 [UnavailablePlanSecurityLlm]을 써서 검사가 늘 실패(ERR-RAG-06)합니다. 판정 LLM을 붙이기 전에는 RAG를 켜지 않습니다.
 *
 * 모델 파일이 없거나 문서 수집이 실패하면 기동이 실패합니다. RAG를 켠 이미지가 잘못 만들어졌다는 뜻이므로 바로 알 수 있게 합니다.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "gscode.rag", name = ["enabled"], havingValue = "true")
class RagConfiguration {
    @Bean
    fun ragEmbedder(
        properties: RagProperties,
        models: ObjectProvider<EmbeddingModel>,
    ): RagEmbedder =
        models.ifAvailable?.let { RagEmbedder(it, it.javaClass.simpleName) }
            ?: RagEmbedder.e5(E5EmbeddingModel(Path.of(properties.modelDir), properties.intraOpThreads))

    @Bean
    fun ragRepository(jdbc: NamedParameterJdbcTemplate) = RagRepository(jdbc)

    @Bean
    fun policySearcher(
        embedder: RagEmbedder,
        repository: RagRepository,
        properties: RagProperties,
    ) = PolicySearcher(embedder, repository, properties.similarityThreshold, properties.topK, properties.maxChunksPerFeature)

    @Bean
    fun planReviewer(
        searcher: PolicySearcher,
        llms: ObjectProvider<PlanSecurityLlm>,
        properties: RagProperties,
    ) = PlanReviewer(
        llm = llms.ifAvailable ?: planSecurityLlm(properties.llm),
        policies = searcher,
        timeout = properties.reviewTimeout,
    )

    private fun planSecurityLlm(llm: RagProperties.Llm): PlanSecurityLlm {
        if (!llm.configured) {
            log.warn("판정 LLM 모델(gscode.rag.llm.model)이 비어 있어 공개 요청은 모두 ERR-RAG-06으로 거절됩니다.")
            return UnavailablePlanSecurityLlm()
        }
        log.info("판정 LLM을 연결합니다. {}", llm)
        return OpenAiPlanSecurityLlm(OpenAiChatClient(OpenAiChatSettings(llm.baseUrl, llm.model, llm.apiKey, llm.requestTimeout)))
    }

    @Bean
    fun governanceIngestor(
        jdbc: NamedParameterJdbcTemplate,
        repository: RagRepository,
        embedder: RagEmbedder,
        transactions: TransactionTemplate,
    ) = GovernanceIngestor(jdbc, repository, embedder, transactions)

    /** 기동할 때 리소스의 정책 문서를 DB에 맞춥니다. 바뀐 문서만 다시 임베딩합니다. */
    @Bean
    fun governanceIngestRunner(ingestor: GovernanceIngestor) = ApplicationRunner { ingestor.ingest(GovernanceDocumentLoader.load()) }

    private companion object {
        val log = LoggerFactory.getLogger(RagConfiguration::class.java)
    }
}
