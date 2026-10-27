package kr.co.gscode.common.rules

import java.util.concurrent.ConcurrentSkipListMap

/** 테스트용 메모리 저장소입니다. S3의 조건부 업로드(ifNoneMatch)처럼 이미 있는 객체는 만들지 않습니다. */
class MemoryRuleStore : WritableRuleStore {
    val objects = ConcurrentSkipListMap<String, String>()

    /** true면 모든 호출이 저장소 장애처럼 실패합니다. */
    var unavailable = false

    override fun read(key: String): String? {
        check(!unavailable) { "S3 장애" }
        return objects[key]
    }

    override fun versionNames(): List<String> {
        check(!unavailable) { "S3 장애" }
        return objects.keys
            .filter { it.startsWith(RuleBundles.POLICIES_PREFIX) }
            .map { it.removePrefix(RuleBundles.POLICIES_PREFIX).substringBefore('/') }
            .distinct()
    }

    override fun create(
        key: String,
        bytes: ByteArray,
    ) {
        check(!unavailable) { "S3 장애" }
        if (objects.putIfAbsent(key, bytes.toString(Charsets.UTF_8)) != null) throw RuleObjectExistsException(key)
    }

    override fun put(
        key: String,
        bytes: ByteArray,
    ) {
        check(!unavailable) { "S3 장애" }
        objects[key] = bytes.toString(Charsets.UTF_8)
    }

    override fun keys(prefix: String): List<String> {
        check(!unavailable) { "S3 장애" }
        return objects.keys.filter { it.startsWith(prefix) }
    }

    override fun delete(key: String) {
        check(!unavailable) { "S3 장애" }
        objects.remove(key)
    }
}
