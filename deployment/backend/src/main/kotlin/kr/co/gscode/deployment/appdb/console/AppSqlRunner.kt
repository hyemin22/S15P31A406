package kr.co.gscode.deployment.appdb.console

import java.sql.Connection
import java.sql.ResultSet
import java.time.Duration

/**
 * SQL 콘솔의 문장 하나를 새 연결의 한 트랜잭션에서 실행합니다(ADR 0035 10절 「안전장치」).
 *
 * - 트랜잭션 처음에 `SET LOCAL statement_timeout`·`lock_timeout`을 겁니다. 연결을 다시 쓰지 않으므로 세션 설정이 남지 않습니다.
 * - [readOnly]면 `SET TRANSACTION READ ONLY`로 먼저 막습니다. 쓰기 문장이면 DB가 SQLSTATE `25006`으로 거절합니다(문장을 해석하지 않음).
 * - 결과는 [Limits.maxRows]행, 셀은 [Limits.maxCellChars]자, 전체는 [Limits.maxResponseBytes]까지만 담고 넘치면 `truncated`입니다.
 * - 오류는 [java.sql.SQLException] 그대로 던지고 트랜잭션은 되돌립니다. 연결은 부르는 쪽이 닫습니다.
 */
object AppSqlRunner {
    /** 실행 한도입니다. 담당자 콘솔(SQL-01)은 [OWNER], 관리자 콘솔(SQL-02)은 문장 시간만 60초입니다. */
    data class Limits(
        val statementTimeout: Duration,
        val lockTimeout: Duration = Duration.ofSeconds(3),
        val maxRows: Int = 500,
        val maxCellChars: Int = 1_000,
        val maxResponseBytes: Int = 2 * 1024 * 1024,
    ) {
        companion object {
            val OWNER = Limits(statementTimeout = Duration.ofSeconds(10))
            val ADMIN = Limits(statementTimeout = Duration.ofSeconds(60))
        }
    }

    data class Column(
        val name: String,
        val type: String,
    )

    /** 실행 결과입니다. 조회면 [columns]·[rows], 쓰기·DDL이면 [updateCount]가 있습니다. */
    data class Result(
        val columns: List<Column>,
        val rows: List<List<String?>>,
        val hasResultSet: Boolean,
        /** 조회는 돌려준 행 수, 그 밖은 바뀐 행 수(드라이버가 모르면 0)입니다. */
        val rowCount: Long,
        val truncated: Boolean,
    )

    fun execute(
        connection: Connection,
        statement: String,
        readOnly: Boolean,
        limits: Limits,
    ): Result {
        connection.autoCommit = false
        try {
            connection.createStatement().use { setup ->
                if (readOnly) setup.execute("SET TRANSACTION READ ONLY")
                setup.execute("SET LOCAL statement_timeout = ${limits.statementTimeout.toMillis()}")
                setup.execute("SET LOCAL lock_timeout = ${limits.lockTimeout.toMillis()}")
            }
            val result =
                connection.createStatement().use { jdbc ->
                    // 한 행을 더 받아 잘렸는지 압니다. maxRows는 서버에 보내는 Execute 행 수 제한이라 나머지 행을 읽지 않습니다.
                    jdbc.maxRows = limits.maxRows + 1
                    if (jdbc.execute(statement)) {
                        jdbc.resultSet.use { read(it, limits) }
                    } else {
                        Result(emptyList(), emptyList(), false, jdbc.largeUpdateCount.coerceAtLeast(0), false)
                    }
                }
            connection.commit()
            return result
        } catch (e: Exception) {
            runCatching { connection.rollback() }
            throw e
        }
    }

    private fun read(
        rs: ResultSet,
        limits: Limits,
    ): Result {
        val meta = rs.metaData
        val columns = (1..meta.columnCount).map { Column(meta.getColumnLabel(it), meta.getColumnTypeName(it)) }
        val rows = mutableListOf<List<String?>>()
        var bytes = columns.sumOf { it.name.length + it.type.length }
        var truncated = false
        while (rs.next()) {
            if (rows.size == limits.maxRows) {
                truncated = true
                break
            }
            val row =
                columns.indices.map { index ->
                    rs.getString(index + 1)?.let { value ->
                        if (value.length > limits.maxCellChars) {
                            truncated = true
                            value.take(limits.maxCellChars)
                        } else {
                            value
                        }
                    }
                }
            bytes += row.sumOf { (it?.toByteArray(Charsets.UTF_8)?.size ?: 4) + CELL_OVERHEAD }
            if (bytes > limits.maxResponseBytes) {
                truncated = true
                break
            }
            rows += row
        }
        return Result(columns, rows, true, rows.size.toLong(), truncated)
    }

    /** JSON의 따옴표·쉼표 몫입니다. */
    private const val CELL_OVERHEAD = 3
}
