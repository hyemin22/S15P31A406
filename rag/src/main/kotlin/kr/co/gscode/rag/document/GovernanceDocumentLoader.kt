package kr.co.gscode.rag.document

import org.springframework.core.io.support.PathMatchingResourcePatternResolver

/** 클래스패스 `governance/` 폴더의 Markdown 문서를 모두 읽습니다. 문서 ID는 파일 이름에서 `.md`를 뺀 값입니다. */
object GovernanceDocumentLoader {
    const val LOCATION = "classpath*:governance/*.md"

    fun load(location: String = LOCATION): List<GovernanceDocument> =
        PathMatchingResourcePatternResolver()
            .getResources(location)
            .map { resource ->
                val id = requireNotNull(resource.filename).removeSuffix(".md")
                GovernanceDocumentParser.parse(id, resource.inputStream.use { String(it.readAllBytes()) })
            }.sortedBy { it.id }
            .also { documents ->
                val duplicated = documents.groupBy { it.id }.filterValues { it.size > 1 }.keys
                require(duplicated.isEmpty()) { "같은 이름의 정책 문서가 여러 개입니다: $duplicated" }
            }
}
