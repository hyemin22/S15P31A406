package kr.co.gscode.auth

import kr.co.gscode.auth.accesscache.config.AccessCacheProperties
import kr.co.gscode.auth.accesscache.service.AccessCacheMaintenance
import kr.co.gscode.auth.accesscache.service.AccessCacheService
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.postgresql.PGConnection
import org.postgresql.PGNotification
import java.sql.Connection
import java.sql.SQLException
import java.sql.Statement
import javax.sql.DataSource

class AccessCacheMaintenanceTests {
    private val cache = mock(AccessCacheService::class.java)
    private val source = mock(DataSource::class.java)
    private val connection = mock(Connection::class.java)
    private val postgres = mock(PGConnection::class.java)
    private val statement = mock(Statement::class.java)

    @Test
    fun listenCommitsBeforeInvalidationAndReusesConnectionForNotifications() {
        given(source.connection).willReturn(connection)
        given(connection.createStatement()).willReturn(statement)
        given(connection.unwrap(PGConnection::class.java)).willReturn(postgres)
        given(postgres.getNotifications(1)).willReturn(emptyArray())
        val maintenance = AccessCacheMaintenance(cache, source, AccessCacheProperties())
        try {
            maintenance.receiveChanges()
            val order = org.mockito.Mockito.inOrder(connection, statement, cache)
            order.verify(connection).autoCommit = true
            order.verify(statement).execute("LISTEN gscode_access_changed")
            order.verify(cache).invalidateApps()
            order.verify(cache).invalidateMembers()
            clearInvocations(cache)
            val change = mock(PGNotification::class.java)
            given(change.parameter).willReturn("apps")
            given(postgres.getNotifications(1)).willReturn(arrayOf(change))
            maintenance.receiveChanges()
            verify(cache).invalidateApps()
            verify(cache, never()).invalidateMembers()
            verify(source).connection
        } finally {
            maintenance.close()
        }
        verify(statement).execute("UNLISTEN gscode_access_changed")
        verify(connection).close()
    }

    @Test
    fun listenerReconnectsAndInvalidatesBothCachesAfterConnectionLoss() {
        given(source.connection).willThrow(SQLException("unavailable")).willReturn(connection)
        given(connection.createStatement()).willReturn(statement)
        given(connection.unwrap(PGConnection::class.java)).willReturn(postgres)
        val maintenance = AccessCacheMaintenance(cache, source, AccessCacheProperties())
        try {
            maintenance.receiveChanges()
            verify(cache, never()).invalidateApps()
            maintenance.receiveChanges()
            verify(cache).invalidateApps()
            verify(cache).invalidateMembers()
        } finally {
            maintenance.close()
        }
    }
}
