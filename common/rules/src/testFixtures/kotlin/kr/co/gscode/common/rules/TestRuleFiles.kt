package kr.co.gscode.common.rules

import java.nio.file.Files
import java.nio.file.Path

/** 저장소의 Git 규칙 파일(development-guardrail/policies)을 테스트 데이터로 읽습니다. */
object TestRuleFiles {
    val root: Path by lazy {
        generateSequence(Path.of("").toAbsolutePath()) { it.parent }
            .first { Files.isDirectory(it.resolve("development-guardrail/policies")) }
    }

    fun git(): List<RuleFile> {
        val source = root.resolve("development-guardrail/policies")
        return Files.walk(source).use { paths ->
            paths
                .filter { it.fileName.toString().matches(Regex("G-\\d{2}\\.md")) }
                .sorted()
                .toList()
                .map { RuleFile(source.relativize(it).toString().replace('\\', '/'), Files.readString(it)) }
        }
    }

    /** Git 규칙에 아직 없는 다음 규칙 id입니다. 새 규칙을 더하는 테스트가 Git 규칙과 겹치지 않게 씁니다. */
    fun unusedRuleId(): String {
        val last =
            git().maxOf {
                it.path
                    .substringAfterLast("/G-")
                    .removeSuffix(".md")
                    .toInt()
            }
        return "G-%02d".format(last + 1)
    }
}
