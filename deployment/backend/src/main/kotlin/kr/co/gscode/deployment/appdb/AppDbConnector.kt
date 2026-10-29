package kr.co.gscode.deployment.appdb

import java.sql.Connection
import java.sql.DriverManager
import java.util.Properties

/**
 * 앱 DB 서버 접속 정보 하나입니다. libpq 도구(`pg_dump`, `pg_restore`)에는 [environment]로, JDBC에는 [AppDbConnector]로 넘깁니다.
 * 비밀번호(IAM 토큰)는 명령 인자·로그에 넣지 않습니다.
 */
class PgEndpoint(
    val host: String,
    val port: Int,
    val database: String,
    val user: String,
    private val password: String,
    val sslMode: String,
) {
    /** libpq 환경 변수입니다. 자식 프로세스 환경으로만 넘깁니다. */
    fun environment(): Map<String, String> =
        mapOf(
            "PGHOST" to host,
            "PGPORT" to port.toString(),
            "PGDATABASE" to database,
            "PGUSER" to user,
            "PGPASSWORD" to password,
            "PGSSLMODE" to sslMode,
            "PGCONNECT_TIMEOUT" to CONNECT_TIMEOUT_SECONDS.toString(),
            "PGAPPNAME" to APPLICATION_NAME,
        )

    fun connect(): Connection {
        val properties =
            Properties().apply {
                setProperty("user", user)
                setProperty("password", password)
                setProperty("sslmode", sslMode)
                setProperty("connectTimeout", CONNECT_TIMEOUT_SECONDS.toString())
                setProperty("ApplicationName", APPLICATION_NAME)
            }
        return DriverManager.getConnection("jdbc:postgresql://$host:$port/$database", properties)
    }

    override fun toString(): String = "PgEndpoint(host=$host, port=$port, database=$database, user=$user)"

    companion object {
        const val CONNECT_TIMEOUT_SECONDS = 10
        const val APPLICATION_NAME = "gscode-app-db"
    }
}

/** 앱 DB 서버에 접속합니다. 연결은 작업마다 새로 열고 닫습니다(풀을 두지 않음, ADR 7절 「플랫폼의 앱 DB 작업」 몫). */
class AppDbConnector(
    private val host: String,
    private val port: Int,
    private val credentials: AppDbCredentials,
) {
    fun endpoint(
        database: String,
        user: String,
    ): PgEndpoint = PgEndpoint(host, port, database, user, credentials.password(user), credentials.sslMode)

    fun <T> withConnection(
        database: String,
        user: String,
        block: (Connection) -> T,
    ): T = endpoint(database, user).connect().use(block)
}
