package kr.co.gscode.app.global.db

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.springframework.beans.factory.DisposableBean
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component

/**
 * 회사 데이터가 있는 공용 데이터 DB 연결입니다(ADR 0040). 앱 전용 DB(JPA)와 다른 DB입니다.
 *
 * - 배포 플랫폼은 공개 요청이 승인된 공개 pod에만 `GSCODE_SHARED_DATA_URL`·`USERNAME`(로컬은 `PASSWORD`)을 넣습니다.
 *   확인용 배포와 로컬 실행에는 값이 없으므로 [isAvailable]이 false이고 [jdbcClient]는 [SharedDataUnavailableException]을 던집니다.
 * - 공용 데이터 DB는 읽기 전용입니다. 데이터 소스에서 받은 테이블을 `SELECT`만 할 수 있고, 연결도 읽기 전용(`readOnly`)으로 엽니다.
 * - DataSource 빈으로 등록하지 않습니다. DataSource 빈이 하나 더 생기면 앱 DB 자동 구성이 꺼지기 때문입니다.
 * - 연결은 처음 쓸 때 맺습니다. 권한을 받기 전이나 회수된 뒤에도 앱은 뜨고, 그 요청만 실패합니다.
 */
@Component
class SharedData(
    @Value("\${gscode.shared-data.url:}") url: String,
    @Value("\${gscode.shared-data.username:}") username: String,
    @Value("\${gscode.shared-data.password:}") password: String,
) : DisposableBean {
    private val dataSource: HikariDataSource? =
        url.takeIf { it.isNotBlank() }?.let {
            HikariDataSource(
                HikariConfig().apply {
                    poolName = "shared-data"
                    driverClassName = "software.amazon.jdbc.Driver"
                    jdbcUrl = it
                    this.username = username
                    if (password.isNotEmpty()) this.password = password
                    // 자동 커밋에서도 읽기 전용으로 엽니다(PostgreSQL 드라이버 기본값은 트랜잭션 안에서만 적용).
                    isReadOnly = true
                    addDataSourceProperty("readOnlyMode", "always")
                    // 공개 제한 계정의 연결 한도(5)를 앱 DB 연결과 나눠 쓰므로 pod마다 하나만 씁니다.
                    maximumPoolSize = 1
                    minimumIdle = 0
                    // 시작할 때 접속하지 않습니다(권한이 늦게 들어와도 앱은 뜸).
                    initializationFailTimeout = -1
                    idleTimeout = 300_000
                    connectionTimeout = 5_000
                },
            )
        }
    private val client: JdbcClient? = dataSource?.let(JdbcClient::create)

    /** 이 pod가 공용 데이터 DB에 접속할 수 있는지입니다. 공개 승인 전(확인용 배포)과 로컬 실행에서는 false입니다. */
    val isAvailable: Boolean get() = client != null

    /** 공용 데이터 DB를 조회합니다(읽기 전용). 쓸 수 없는 pod에서는 [SharedDataUnavailableException]입니다. */
    fun jdbcClient(): JdbcClient = client ?: throw SharedDataUnavailableException()

    override fun destroy() {
        dataSource?.close()
    }
}

/** 공용 데이터 DB를 쓸 수 없는 pod입니다. 화면에는 「공개 승인 뒤에 쓸 수 있는 데이터」라고 안내합니다. */
class SharedDataUnavailableException : IllegalStateException("공용 데이터는 공개 승인된 앱에서만 쓸 수 있습니다.")
