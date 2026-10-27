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
}
