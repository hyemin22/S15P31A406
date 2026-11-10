package kr.co.gscode.app.global.db

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.springframework.beans.factory.DisposableBean
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component

/**
 * 회사 데이터가 있는 공용 데이터 DB 연결입니다(ADR 0041). 앱 전용 DB(JPA)와 다른 DB입니다.
 *
 * - 배포 플랫폼은 공개 요청이 승인된 공개 pod에 회사 데이터 DB의 `GSCODE_SHARED_DATA_URL`·`USERNAME`(로컬은 `PASSWORD`)을 넣습니다.
 * - 확인용 배포에는 같은 값으로 **개발용 샘플 DB**(관리자가 넣은 지어낸 값, ADR 0055)를 넣고 `GSCODE_SHARED_DATA_SAMPLE=true`를 줍니다.
 *   테이블 이름·열이 같으므로 코드는 그대로 돌고, 화면에는 [isSample]로 「샘플 데이터」라고 표시합니다.
 * - 값이 없는 실행(로컬, 데이터 소스가 없는 앱)에서는 [isAvailable]이 false이고 [jdbcClient]는 [SharedDataUnavailableException]을 던집니다.
 *   로컬은 GSCode MCP `get_data_source_sample`로 받은 샘플을 로컬 PostgreSQL에 넣고 이 값을 직접 주면 같은 코드로 시험할 수 있습니다.
 * - 공용 데이터 DB는 읽기 전용입니다. 데이터 소스에서 받은 테이블을 `SELECT`만 할 수 있고, 연결도 읽기 전용(`readOnly`)으로 엽니다.
 * - DataSource 빈으로 등록하지 않습니다. DataSource 빈이 하나 더 생기면 앱 DB 자동 구성이 꺼지기 때문입니다.
 * - 연결은 처음 쓸 때 맺습니다. 권한을 받기 전이나 회수된 뒤에도 앱은 뜨고, 그 요청만 실패합니다.
 */
@Component
class SharedData(
    @Value("\${gscode.shared-data.url:}") url: String,
    @Value("\${gscode.shared-data.username:}") username: String,
    @Value("\${gscode.shared-data.password:}") password: String,
    @Value("\${gscode.shared-data.sample:false}") sample: Boolean,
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

    /** 이 pod가 공용 데이터 DB에 접속할 수 있는지입니다. 값이 없는 실행(로컬 등)에서는 false입니다. */
    val isAvailable: Boolean get() = client != null

    /** 접속한 DB가 회사 데이터가 아니라 개발용 샘플(확인용 배포)인지입니다. 화면에 「샘플 데이터」라고 표시합니다. */
    val isSample: Boolean = sample && client != null

    /** 공용 데이터 DB를 조회합니다(읽기 전용). 쓸 수 없는 pod에서는 [SharedDataUnavailableException]입니다. */
    fun jdbcClient(): JdbcClient = client ?: throw SharedDataUnavailableException()

    override fun destroy() {
        dataSource?.close()
    }
}

/** 공용 데이터 DB를 쓸 수 없는 실행입니다. 화면에는 「확인용 배포·공개 승인 뒤에 쓸 수 있는 데이터」라고 안내합니다. */
class SharedDataUnavailableException : IllegalStateException("공용 데이터 DB 접속 정보가 없습니다. 확인용 배포에서는 샘플을, 공개 승인 뒤에는 회사 데이터를 씁니다.")
