package kr.co.gscode.deployment.appdb.console

/**
 * SQL 콘솔이 DB에 보내기 전에 문장을 거르는 규칙입니다(ADR 0035 10절 「안전장치」).
 *
 * - **한 문장만**: 문자열·식별자·달러 인용·주석 밖의 `;` 뒤에 다른 내용이 있으면 거절합니다. JDBC 드라이버는 `;`로 나눠 여러 문장을 보내므로 서버에만 맡기지 않습니다.
 *   맨 끝의 `;` 하나는 떼고 보냅니다.
 * - **막는 문장**: 트랜잭션 제어(`BEGIN`, `COMMIT`, `ROLLBACK`, `SAVEPOINT` 등), `SET`·`RESET`(`SET ROLE`·`SET SESSION AUTHORIZATION` 포함), `COPY`, `LISTEN`·`NOTIFY`, `DO` 등은
 *   실행 전에 거절합니다. 요청마다 새 연결·한 트랜잭션이라는 전제를 깨거나 서버 파일·세션 상태에 닿는 문장입니다.
 * - 문장의 뜻(읽기·쓰기)은 해석하지 않습니다. 공개 DB 쓰기 여부는 `READ ONLY` 트랜잭션으로 DB가 판정합니다.
 */
object SqlStatementGuard {
    /** 문장 하나의 최대 길이(글자)입니다. 감사 기록에 원문을 남기므로 제한합니다. */
    const val MAX_LENGTH = 20_000

    /** 첫 낱말로 거절하는 문장입니다. */
    val BLOCKED_KEYWORDS =
        setOf(
            "BEGIN",
            "START",
            "COMMIT",
            "END",
            "ROLLBACK",
            "ABORT",
            "SAVEPOINT",
            "RELEASE",
            "PREPARE",
            "SET",
            "RESET",
            "DISCARD",
            "COPY",
            "LISTEN",
            "UNLISTEN",
            "NOTIFY",
            "DO",
        )

    /** 검사 결과입니다. 통과하면 [statement]에 맨 끝 `;`를 뗀 문장이 있고, 거절하면 [reason]이 있습니다. */
    data class Result(
        val statement: String?,
        val keyword: String?,
        val reason: String?,
    ) {
        val allowed: Boolean get() = reason == null
    }

    fun check(sql: String): Result {
        val tokens = scan(sql)
        val firstWord = tokens.firstWord?.uppercase()
        return when {
            tokens.unterminated -> Result(null, firstWord, "닫히지 않은 따옴표나 주석이 있습니다.")
            tokens.firstWord == null -> Result(null, null, "실행할 문장이 없습니다.")
            tokens.extraAfterSemicolon -> Result(null, firstWord, "한 번에 한 문장만 실행할 수 있습니다.")
            firstWord in BLOCKED_KEYWORDS ->
                Result(null, firstWord, "$firstWord 문장은 콘솔에서 실행할 수 없습니다. 트랜잭션·세션 설정·파일 복사는 막혀 있습니다.")
            else -> Result(sql.substring(0, tokens.statementEnd).trim(), firstWord, null)
        }
    }

    private class Scan(
        val firstWord: String?,
        /** 문장이 끝나는 위치(첫 최상위 `;` 앞, 없으면 길이)입니다. */
        val statementEnd: Int,
        val extraAfterSemicolon: Boolean,
        val unterminated: Boolean,
    )

    /** PostgreSQL 어휘 규칙으로 최상위 `;`와 첫 낱말을 찾습니다. 문자열(`'…'`, `E'…'`), 식별자(`"…"`), 달러 인용(`$tag$…$tag$`), 주석(`--`, 중첩 `/* */`)을 건너뜁니다. */
    private fun scan(sql: String): Scan {
        var i = 0
        var firstWord: String? = null
        var semicolon = -1
        var extra = false
        val n = sql.length
        while (i < n) {
            val c = sql[i]
            when {
                c.isWhitespace() -> i++
                c == '-' && sql.startsWith("--", i) -> {
                    val end = sql.indexOf('\n', i)
                    i = if (end < 0) n else end + 1
                }
                c == '/' && sql.startsWith("/*", i) -> {
                    i = skipBlockComment(sql, i) ?: return Scan(firstWord, n, extra, true)
                }
                c == ';' -> {
                    if (semicolon < 0) semicolon = i
                    i++
                }
                else -> {
                    if (semicolon >= 0) extra = true
                    i =
                        when {
                            c == '\'' -> skipQuoted(sql, i + 1, '\'', backslash = isEscapeString(sql, i))
                            c == '"' -> skipQuoted(sql, i + 1, '"', backslash = false)
                            c == '$' && dollarTag(sql, i) != null -> skipDollar(sql, i, dollarTag(sql, i)!!)
                            c.isLetter() || c == '_' -> {
                                val start = i
                                while (i < n && (sql[i].isLetterOrDigit() || sql[i] == '_' || sql[i] == '$')) i++
                                if (firstWord == null) firstWord = sql.substring(start, i)
                                // E'…' 같은 접두 문자열은 다음 반복에서 따옴표로 처리합니다.
                                i
                            }
                            else -> i + 1
                        } ?: return Scan(firstWord, n, extra, true)
                }
            }
        }
        return Scan(firstWord, if (semicolon < 0) n else semicolon, extra, false)
    }

    /** `E'…'`(대소문자 무관) 바로 앞이 낱말의 일부가 아닌 `E`면 백슬래시 이스케이프 문자열입니다. */
    private fun isEscapeString(
        sql: String,
        quote: Int,
    ): Boolean {
        if (quote == 0 || !sql[quote - 1].equals('E', ignoreCase = true)) return false
        return quote < 2 || !(sql[quote - 2].isLetterOrDigit() || sql[quote - 2] == '_')
    }

    private fun skipQuoted(
        sql: String,
        from: Int,
        quote: Char,
        backslash: Boolean,
    ): Int? {
        var i = from
        while (i < sql.length) {
            val c = sql[i]
            when {
                backslash && c == '\\' -> i += 2
                c == quote && i + 1 < sql.length && sql[i + 1] == quote -> i += 2
                c == quote -> return i + 1
                else -> i++
            }
        }
        return null
    }

    private fun skipBlockComment(
        sql: String,
        from: Int,
    ): Int? {
        var depth = 0
        var i = from
        while (i < sql.length) {
            when {
                sql.startsWith("/*", i) -> {
                    depth++
                    i += 2
                }
                sql.startsWith("*/", i) -> {
                    depth--
                    i += 2
                    if (depth == 0) return i
                }
                else -> i++
            }
        }
        return null
    }

    private val DOLLAR_TAG = Regex("""\$([A-Za-z_][A-Za-z0-9_]*)?\$""")

    /** `$tag$` 또는 `$$`. 앞이 낱말 글자면(`a$1$`) 인용이 아닙니다. */
    private fun dollarTag(
        sql: String,
        at: Int,
    ): String? {
        if (at > 0 && (sql[at - 1].isLetterOrDigit() || sql[at - 1] == '_')) return null
        return DOLLAR_TAG.matchAt(sql, at)?.value
    }

    private fun skipDollar(
        sql: String,
        at: Int,
        tag: String,
    ): Int? {
        val end = sql.indexOf(tag, at + tag.length)
        return if (end < 0) null else end + tag.length
    }
}
