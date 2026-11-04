package kr.co.gscode.rag.llm

import kr.co.gscode.rag.document.GovernanceDocumentLoader
import kr.co.gscode.rag.embedding.E5EmbeddingModel
import kr.co.gscode.rag.embedding.RagEmbedder
import kr.co.gscode.rag.review.Concern
import kr.co.gscode.rag.review.FeatureEvidence
import kr.co.gscode.rag.review.Judgment
import kr.co.gscode.rag.review.PlanFeature
import kr.co.gscode.rag.review.PlanReviewer
import kr.co.gscode.rag.review.PlanSecurityLlm
import kr.co.gscode.rag.search.PolicyLookup
import kr.co.gscode.rag.store.PolicyChunk
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 실제 OpenAI 호환 LLM(기본: Ollama 클라우드)으로 기획서 보안 검토를 끝까지 돌려 보는 실측 테스트입니다(ADR 0046).
 * DB 대신 메모리에서 정책 문서를 e5-small로 임베딩해 찾고(배포 백엔드의 PolicySearcher와 같은 규칙), 추출·판정은 실제 LLM을 부릅니다.
 *
 * `RAG_LLM_API_KEY` 환경 변수와 e5 모델 파일(`./gradlew :rag:downloadE5Model`)이 있을 때만 돕니다. CI에는 key가 없으므로 건너뜁니다.
 * 모델은 `RAG_LLM_MODEL`(기본 `gemma4:31b`), 주소는 `RAG_LLM_BASE_URL`(기본 Ollama 클라우드)입니다.
 * LLM 답은 매번 다를 수 있으므로 형식만 검사하고, 내용은 `build/live-llm/plan-review.md`에 남겨 사람이 읽습니다.
 *
 * ```
 * RAG_LLM_API_KEY=... RAG_LLM_MODEL=gemma4:31b ./gradlew :rag:test --tests "*OpenAiPlanSecurityLlmLiveTest" --rerun
 * ```
 */
class OpenAiPlanSecurityLlmLiveTest {
    @Test
    fun `실제 LLM으로 기획서를 추출·판정하고 결과를 보고서로 남긴다`() {
        val apiKey = System.getenv("RAG_LLM_API_KEY").orEmpty()
        assumeTrue(apiKey.isNotBlank(), "RAG_LLM_API_KEY가 없어 실측 테스트를 건너뜁니다.")
        val modelDir = Path.of(System.getProperty("gscode.rag.model-dir", "build/models/e5-small"))
        assumeTrue(Files.isRegularFile(modelDir.resolve(E5EmbeddingModel.MODEL_FILE)), "e5 모델 파일이 없어 건너뜁니다: $modelDir")
        val settings =
            OpenAiChatSettings(
                baseUrl = System.getenv("RAG_LLM_BASE_URL").orEmpty().ifBlank { "https://ollama.com/v1" },
                model = System.getenv("RAG_LLM_MODEL").orEmpty().ifBlank { "gemma4:31b" },
                apiKey = apiKey,
            )

        E5EmbeddingModel(modelDir).use { model ->
            val lookup = InMemoryPolicyLookup(RagEmbedder.e5(model))
            val llm = RecordingLlm(OpenAiPlanSecurityLlm(OpenAiChatClient(settings)))
            val started = System.nanoTime()

            val outcome = PlanReviewer(llm, lookup, timeout = Duration.ofMinutes(5)).review(PLAN, "fullstack")

            val elapsed = Duration.ofNanos(System.nanoTime() - started)
            writeReport(settings, elapsed, llm, outcome.items)
            assertTrue(llm.features.isNotEmpty(), "기획서에서 기능을 하나도 찾지 못했습니다.")
            assertTrue(llm.features.any { it.concerns.isNotEmpty() }, "보안 관심사를 하나도 찾지 못했습니다.")
            assertTrue(outcome.items.map { it.featureId } == llm.features.map { it.featureId })
        }
    }

    /** 배포 백엔드의 PolicySearcher와 같은 규칙(질의 `"{주제} {사실}"`, 상위 5개, 유사도 0.80 이상, 기능당 8개)으로 메모리에서 찾습니다. */
    private class InMemoryPolicyLookup(
        private val embedder: RagEmbedder,
    ) : PolicyLookup {
        private val chunks: List<PolicyChunk>
        private val vectors: List<FloatArray>

        init {
            var id = 0L
            chunks =
                GovernanceDocumentLoader.load().flatMap { document ->
                    document.chunks.map {
                        PolicyChunk(++id, document.id, document.title, document.source, it.heading, it.text, it.platformHandled, 0.0)
                    }
                }
            vectors = embedder.embedPassages(chunks.map { it.content })
        }

        override fun find(concerns: List<Concern>): List<PolicyChunk> =
            concerns
                .flatMap { search("${it.topic.label} ${it.statement}") }
                .groupBy { it.chunkId }
                .map { (_, hits) -> hits.maxBy { it.score } }
                .sortedWith(compareByDescending<PolicyChunk> { it.score }.thenBy { it.chunkId })
                .take(MAX_PER_FEATURE)

        private fun search(query: String): List<PolicyChunk> {
            val q = embedder.embedQuery(query)
            return chunks
                .mapIndexed { index, chunk -> chunk.copy(score = dot(q, vectors[index])) }
                .sortedByDescending { it.score }
                .take(TOP_K)
                .filter { it.score >= THRESHOLD }
        }

        private fun dot(
            a: FloatArray,
            b: FloatArray,
        ): Double = a.indices.sumOf { (a[it] * b[it]).toDouble() }
    }

    /** 실제 LLM을 그대로 부르고, 보고서를 위해 추출 결과와 판정 입력·출력을 남깁니다. */
    private class RecordingLlm(
        private val delegate: PlanSecurityLlm,
    ) : PlanSecurityLlm {
        var features: List<PlanFeature> = emptyList()
        var evidence: List<FeatureEvidence> = emptyList()
        var judgments: List<Judgment> = emptyList()
        var extractTime: Duration = Duration.ZERO
        var judgeTime: Duration = Duration.ZERO

        override fun extract(
            planMarkdown: String,
            projectType: String,
        ): List<PlanFeature> {
            val started = System.nanoTime()
            return delegate.extract(planMarkdown, projectType).also {
                features = it
                extractTime = Duration.ofNanos(System.nanoTime() - started)
            }
        }

        override fun judge(evidence: List<FeatureEvidence>): List<Judgment> {
            this.evidence = evidence
            val started = System.nanoTime()
            return delegate.judge(evidence).also {
                judgments = it
                judgeTime = Duration.ofNanos(System.nanoTime() - started)
            }
        }
    }

    private fun writeReport(
        settings: OpenAiChatSettings,
        elapsed: Duration,
        llm: RecordingLlm,
        items: List<kr.co.gscode.rag.review.FeatureResult>,
    ) {
        val report =
            buildString {
                appendLine("# 기획서 보안 검토 실측")
                appendLine()
                appendLine("- 모델: ${settings.model} (${settings.baseUrl})")
                appendLine("- 전체 ${elapsed.toMillis()}ms, 추출 ${llm.extractTime.toMillis()}ms, 판정 ${llm.judgeTime.toMillis()}ms")
                appendLine()
                appendLine("## ① 추출된 기능과 관심사")
                llm.features.forEach { feature ->
                    appendLine("- ${feature.featureId} ${feature.featureName}")
                    feature.concerns.forEach { appendLine("  - [${it.topic.name}] ${it.statement}") }
                }
                appendLine()
                appendLine("## ② 기능별로 찾은 정책 조각 (판정에 넘긴 것)")
                llm.evidence.forEach { item ->
                    appendLine("- ${item.feature.featureId} ${item.feature.featureName}")
                    item.chunks.forEach {
                        appendLine(
                            "  - #${it.chunkId} ${it.documentTitle} › ${it.heading} (유사도 ${"%.3f".format(
                                it.score,
                            )}, 플랫폼 처리 ${it.platformHandled})",
                        )
                    }
                }
                appendLine()
                appendLine("## ③ LLM 판정 원본")
                llm.judgments.forEach { appendLine("- ${it.featureId}: ${it.opinion ?: "의견 없음"}") }
                appendLine()
                appendLine("## ④ 검증 후 최종 의견")
                items.forEach { item ->
                    val opinion = item.opinion
                    if (opinion == null) {
                        appendLine("- ${item.featureId} ${item.featureName}: 의견 없음")
                    } else {
                        appendLine("- ${item.featureId} ${item.featureName}")
                        appendLine("  - 설명: ${opinion.finding}")
                        appendLine("  - 수정 제안: ${opinion.suggestion ?: "-"}")
                        appendLine("  - 근거: ${opinion.citations.joinToString { "${it.documentTitle} › ${it.heading}" }}")
                    }
                }
            }
        val file = Path.of("build/live-llm/plan-review.md")
        Files.createDirectories(file.parent)
        Files.writeString(file, report)
        println(report)
    }

    private companion object {
        const val TOP_K = 5
        const val THRESHOLD = 0.80
        const val MAX_PER_FEATURE = 8

        /** 실측용 가상의 기획서입니다. 회사 자료가 아니며, 의견이 나오도록 일부러 보안상 고칠 점을 넣었습니다. */
        val PLAN =
            """
            # 부서 출장비 정산 대시보드

            ## 목적
            부서원의 출장비 신청과 정산 현황을 한 화면에서 보고, 정산 담당자가 월말 정산을 빠르게 끝내게 합니다.

            ## 기능
            1. 출장비 현황 차트: 월별·부서별 출장비 합계를 막대 차트로 보여 준다.
            2. 직원별 출장비 엑셀 내려받기: 직원 이름, 사번, 휴대전화 번호, 계좌번호와 출장비 내역을 엑셀로 내려받는다. 로그인한 직원 누구나 내려받을 수 있다.
            3. 영수증 사진 올리기: 출장 영수증 사진을 올린다. 파일 형식과 크기는 제한하지 않는다.
            4. 환율 조회: 해외 출장비를 원화로 바꾸려고 외부 환율 API를 부른다. API 키는 프론트엔드 코드에 넣는다.
            5. 오류 안내: 오류가 나면 서버의 오류 내용(스택 트레이스)을 화면에 그대로 보여 준다.

            ## 데이터
            - 출장비 신청 내역: 앱 전용 DB에 저장한다.
            - 직원 정보: 인사 시스템에서 받은 이름·사번·휴대전화 번호·계좌번호를 앱 DB에 복사해 둔다.
            """.trimIndent()
    }
}
