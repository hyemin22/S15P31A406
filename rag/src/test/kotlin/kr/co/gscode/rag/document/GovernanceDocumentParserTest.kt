package kr.co.gscode.rag.document

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GovernanceDocumentParserTest {
    private val markdown =
        """
        ---
        title: 비밀정보 관리
        source: 테스트 기관, 테스트 지침
        published_on: 2025-10-02
        ---

        문서 소개는 청크가 아닙니다.

        ## 소스 코드의 비밀값
        API 키를 소스 코드에 넣지 않습니다.

        ## 로그인
        플랫폼 처리: 예
        로그인은 플랫폼이 처리합니다.
        """.trimIndent()

    @Test
    fun `머리말과 섹션을 읽고 섹션마다 청크를 만든다`() {
        val document = GovernanceDocumentParser.parse("secret", markdown)

        assertEquals("비밀정보 관리", document.title)
        assertEquals("테스트 기관, 테스트 지침", document.source)
        assertEquals(LocalDate.of(2025, 10, 2), document.publishedOn)
        assertEquals(listOf("소스 코드의 비밀값", "로그인"), document.chunks.map { it.heading })
        assertEquals("비밀정보 관리 - 소스 코드의 비밀값\nAPI 키를 소스 코드에 넣지 않습니다.", document.chunks[0].text)
        assertFalse(document.chunks[0].platformHandled)
    }

    @Test
    fun `플랫폼 처리 표시는 본문에서 빼고 청크에 표시한다`() {
        val chunk = GovernanceDocumentParser.parse("secret", markdown).chunks[1]

        assertTrue(chunk.platformHandled)
        assertEquals("비밀정보 관리 - 로그인\n로그인은 플랫폼이 처리합니다.", chunk.text)
    }

    @Test
    fun `긴 섹션은 문단 단위로 나누고 순서를 이어 붙인다`() {
        val long = "---\ntitle: 긴 문서\nsource: 테스트\n---\n\n## 긴 섹션\n" + (1..3).joinToString("\n\n") { "문단$it ".repeat(20) }

        val chunks = GovernanceDocumentParser.parse("long", long, maxChunkChars = 150).chunks

        assertEquals(listOf(0, 1, 2), chunks.map { it.seq })
        assertTrue(chunks.all { it.heading == "긴 섹션" && it.text.startsWith("긴 문서 - 긴 섹션\n") })
    }

    @Test
    fun `줄바꿈만 다른 문서는 해시가 같다`() {
        assertEquals(
            GovernanceDocumentParser.parse("a", markdown).contentHash,
            GovernanceDocumentParser.parse("a", markdown.replace("\n", "\r\n")).contentHash,
        )
    }

    @Test
    fun `머리말이나 섹션이 없으면 거절한다`() {
        assertFailsWith<IllegalArgumentException> { GovernanceDocumentParser.parse("x", "## 섹션\n본문") }
        assertFailsWith<IllegalArgumentException> { GovernanceDocumentParser.parse("x", "---\ntitle: t\nsource: s\n---\n본문만") }
        assertFailsWith<IllegalArgumentException> { GovernanceDocumentParser.parse("x", "---\nsource: s\n---\n## a\nb") }
    }

    @Test
    fun `리소스의 1차 보안 문서를 모두 읽을 수 있다`() {
        val documents = GovernanceDocumentLoader.load()

        assertTrue(documents.isNotEmpty())
        assertTrue(documents.all { it.chunks.isNotEmpty() && it.source.isNotBlank() })
        assertTrue(documents.flatMap { it.chunks }.all { it.text.length <= 1200 }, "청크가 너무 깁니다.")
    }
}
