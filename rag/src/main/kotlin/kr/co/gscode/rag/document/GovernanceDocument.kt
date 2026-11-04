package kr.co.gscode.rag.document

import java.security.MessageDigest
import java.time.LocalDate

/** 정책 문서 하나입니다. 리소스 `governance/<id>.md`에서 읽습니다. */
data class GovernanceDocument(
    val id: String,
    val title: String,
    val source: String,
    val publishedOn: LocalDate?,
    /** 원문 전체의 SHA-256(16진수). 바뀐 문서만 다시 임베딩하는 데 씁니다. */
    val contentHash: String,
    val chunks: List<DocumentChunk>,
)

/** 검색 단위입니다. [text]는 임베딩하는 원문이며, 앞에 "문서 제목 - 섹션 제목"이 붙습니다. */
data class DocumentChunk(
    val seq: Int,
    val heading: String,
    val text: String,
    /** 로그인·비밀번호·세션처럼 플랫폼이 대신 처리하는 항목입니다. 이 청크만 근거로 든 FAIL은 NEEDS_REVIEW로 낮춥니다. */
    val platformHandled: Boolean,
)

/**
 * 정책 문서 Markdown을 읽어 청크로 나눕니다.
 *
 * ```text
 * ---
 * title: 문서 제목
 * source: 발행 기관·문서명
 * published_on: 2025-10-02        (선택, 발행일 또는 시행일)
 * ---
 *
 * 머리말 아래 첫 `## ` 전까지는 문서 소개이며 청크로 만들지 않습니다.
 *
 * ## 섹션 제목
 * 플랫폼 처리: 예                  (선택, 섹션 본문 첫 줄)
 * 본문…
 * ```
 *
 * 섹션 하나가 청크 하나입니다. 본문이 [maxChunkChars]보다 길면 빈 줄(문단) 단위로 나눕니다.
 * e5-small은 512토큰을 넘으면 자르므로, 한국어 기준으로 그보다 넉넉히 작게 잡습니다.
 */
object GovernanceDocumentParser {
    const val PLATFORM_HANDLED_MARKER = "플랫폼 처리: 예"
    private const val DEFAULT_MAX_CHUNK_CHARS = 700

    fun parse(
        id: String,
        markdown: String,
        maxChunkChars: Int = DEFAULT_MAX_CHUNK_CHARS,
    ): GovernanceDocument {
        val text = markdown.replace("\r\n", "\n")
        require(text.startsWith("---\n")) { "$id: 머리말(---)이 없습니다." }
        val headerEnd = text.indexOf("\n---\n", 4)
        require(headerEnd > 0) { "$id: 머리말이 닫히지 않았습니다." }
        val header =
            text
                .substring(4, headerEnd)
                .lines()
                .filter { it.contains(':') }
                .associate { it.substringBefore(':').trim() to it.substringAfter(':').trim() }
        val title = requireNotNull(header["title"]?.takeIf { it.isNotBlank() }) { "$id: title이 없습니다." }
        val source = requireNotNull(header["source"]?.takeIf { it.isNotBlank() }) { "$id: source가 없습니다." }
        val publishedOn = header["published_on"]?.takeIf { it.isNotBlank() }?.let(LocalDate::parse)

        val body = text.substring(headerEnd + 5)
        val sections = ("\n" + body).split("\n## ").drop(1)
        require(sections.isNotEmpty()) { "$id: ## 섹션이 없습니다." }
        var seq = 0
        val chunks =
            sections.flatMap { section ->
                val heading = section.substringBefore('\n').trim()
                var content = section.substringAfter('\n', "").trim()
                val platformHandled = content.lineSequence().firstOrNull()?.trim() == PLATFORM_HANDLED_MARKER
                if (platformHandled) content = content.substringAfter('\n', "").trim()
                require(heading.isNotBlank() && content.isNotBlank()) { "$id: 제목이나 본문이 빈 섹션이 있습니다." }
                splitParagraphs(content, maxChunkChars).map { part ->
                    DocumentChunk(seq++, heading, "$title - $heading\n$part", platformHandled)
                }
            }
        // 줄바꿈을 맞춘 뒤 해시합니다. Windows에서 CRLF로 체크아웃해도 같은 문서로 봅니다.
        return GovernanceDocument(id, title, source, publishedOn, sha256(text), chunks)
    }

    /** 문단을 순서대로 이어 붙이다가 [maxChars]를 넘기 전에 끊습니다. 한 문단이 더 길면 그 문단만 따로 둡니다. */
    private fun splitParagraphs(
        content: String,
        maxChars: Int,
    ): List<String> {
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        content.split(Regex("\n\\s*\n")).map(String::trim).filter(String::isNotEmpty).forEach { paragraph ->
            if (current.isNotEmpty() && current.length + 2 + paragraph.length > maxChars) {
                parts += current.toString()
                current.clear()
            }
            if (current.isNotEmpty()) current.append("\n\n")
            current.append(paragraph)
        }
        if (current.isNotEmpty()) parts += current.toString()
        return parts
    }

    fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}
