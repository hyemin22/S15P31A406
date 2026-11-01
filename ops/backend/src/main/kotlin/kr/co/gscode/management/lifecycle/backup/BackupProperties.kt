package kr.co.gscode.management.lifecycle.backup

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** #126 공용 DB 백업 설정. 플랫폼 DB와 백업 대상 DB의 접속 정보를 분리한다. */
@ConfigurationProperties("gscode.backup")
class BackupProperties(
    val mode: String = "fake",
    val auth: String = "iam",
    val localPasswordKey: String = "",
    val sharedTablesMode: String = "fake",
    val host: String = "localhost",
    val port: Int = 5432,
    val database: String = "",
    val username: String = "",
    val password: String = "",
    val sslMode: String = "prefer",
    val pgDump: String = "pg_dump",
    val pgRestore: String = "pg_restore",
    val timeout: Duration = Duration.ofMinutes(5),
    val bucket: String = "",
    val region: String = "ap-northeast-2",
    val endpoint: String = "",
    val kmsKeyId: String = "",
)
