package kr.co.gscode.app.global.db

import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import javax.sql.DataSource
import kotlin.test.assertNull

@SpringBootTest
class NoDatabaseTest(
    @Autowired private val context: ApplicationContext,
) {
    @Test
    fun `DB 접속 정보가 없으면 DataSource와 Flyway 없이 뜬다`() {
        assertNull(context.getBeanProvider(DataSource::class.java).ifAvailable)
        assertNull(context.getBeanProvider(Flyway::class.java).ifAvailable)
    }
}
