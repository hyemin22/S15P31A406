package kr.co.gscode.management.metrics.domain

/** 앱 로그의 중요도입니다. 로그 수집기(Fluent Bit, ADR 0030)가 붙인 `level` 라벨(소문자)과 같습니다. */
enum class AppLogLevel {
    ERROR,
    WARN,
    INFO,
    DEBUG,
    TRACE,
    ;

    /** Loki `level` 라벨 값 */
    val label: String get() = name.lowercase()

    companion object {
        /** `level` 라벨 값으로 찾습니다. 수집기가 레벨을 찾지 못한 줄은 `info`라서 없는 값은 없지만, 모르는 값이면 null입니다. */
        fun fromLabel(value: String?): AppLogLevel? = entries.firstOrNull { it.label == value }
    }
}

/**
 * 앱 로그 조회(INT-06)에서 가져올 중요도입니다. 고른 중요도와 그보다 심각한 로그를 가져오고, [ALL]은 모두 가져옵니다.
 *
 * @property levels 가져올 중요도. [ALL]은 null(라벨로 거르지 않음)
 */
enum class AppLogLevelFilter(
    val levels: List<AppLogLevel>?,
) {
    ERROR(listOf(AppLogLevel.ERROR)),
    WARN(listOf(AppLogLevel.ERROR, AppLogLevel.WARN)),
    INFO(listOf(AppLogLevel.ERROR, AppLogLevel.WARN, AppLogLevel.INFO)),
    ALL(null),
}
