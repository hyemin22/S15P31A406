package kr.co.gscode.management.usage.domain

/**
 * 활용도(OPS-05)의 조회 범위입니다(기능 명세서 9.2.2). 오늘(KST)을 포함한 [days]일을 봅니다.
 *
 * @property param 쿼리 파라미터 값
 */
enum class UsageRange(
    val param: String,
    val days: Long,
) {
    WEEK("7d", 7),
    MONTH("30d", 30),
    QUARTER("90d", 90),
    ;

    companion object {
        /** 쿼리 파라미터 값으로 찾습니다. 없는 값이면 null입니다. */
        fun fromParam(value: String): UsageRange? = entries.firstOrNull { it.param == value }
    }
}
