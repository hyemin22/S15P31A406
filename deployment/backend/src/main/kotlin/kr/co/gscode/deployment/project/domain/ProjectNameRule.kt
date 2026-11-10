package kr.co.gscode.deployment.project.domain

/** 등록할 때 같은 표시 이름이 있으면 사용하지 않는 번호를 붙입니다. 주소는 바꾸지 않습니다. */
object ProjectNameRule {
    private const val MAX_LENGTH = 100

    fun available(
        requestedName: String,
        inUse: (String) -> Boolean,
    ): String {
        val base = requestedName.trim()
        if (!inUse(base)) return base

        var number = 2L
        while (true) {
            val suffix = "-${number++}"
            var prefix = base.take(MAX_LENGTH - suffix.length)
            if (prefix.lastOrNull()?.let(Character::isHighSurrogate) == true) prefix = prefix.dropLast(1)
            val candidate = prefix + suffix
            if (!inUse(candidate)) return candidate
        }
    }
}
