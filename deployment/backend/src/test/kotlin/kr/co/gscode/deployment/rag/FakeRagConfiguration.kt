package kr.co.gscode.deployment.rag

import kr.co.gscode.rag.FakeEmbeddingModel
import kr.co.gscode.rag.review.FeatureEvidence
import kr.co.gscode.rag.review.Judgment
import kr.co.gscode.rag.review.PlanFeature
import kr.co.gscode.rag.review.PlanSecurityLlm
import kr.co.gscode.rag.review.PlanSecurityLlmUnavailableException
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean

/**
 * 통합 테스트의 거버넌스 RAG입니다. 모델 파일 없이 [FakeEmbeddingModel]로 임베딩하고, 판정 LLM은 [FakePlanSecurityLlm]으로 바꿉니다.
 * test 프로필은 RAG를 켜 두므로(application-test.yaml), 컨텍스트가 뜰 때 리소스의 정책 문서가 가짜 벡터로 DB에 들어갑니다.
 */
@TestConfiguration(proxyBeanMethods = false)
class FakeRagConfiguration {
    @Bean
    fun fakeEmbeddingModel() = FakeEmbeddingModel()

    @Bean
    fun fakePlanSecurityLlm() = FakePlanSecurityLlm()
}

/** 테스트가 정한 기능 목록과 판정을 돌려줍니다. 정하지 않으면 LLM이 연결되지 않은 것처럼 동작합니다. */
class FakePlanSecurityLlm : PlanSecurityLlm {
    @Volatile
    var features: List<PlanFeature>? = null

    @Volatile
    var judge: (List<FeatureEvidence>) -> List<Judgment> = { emptyList() }

    fun reset() {
        features = null
        judge = { emptyList() }
    }

    override fun extract(
        planMarkdown: String,
        projectType: String,
    ): List<PlanFeature> = features ?: throw PlanSecurityLlmUnavailableException()

    override fun judge(evidence: List<FeatureEvidence>): List<Judgment> = judge.invoke(evidence)
}
