package kr.co.gscode.app.clienterror

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory

// 한 로거의 로그를 모읍니다. MDC가 닫힌 뒤에도 읽을 수 있게 남길 때 MDC를 복사해 둡니다.
class LogCapture(
    loggerClass: Class<*>,
) : AutoCloseable {
    private val logger = LoggerFactory.getLogger(loggerClass) as Logger
    private val appender =
        object : ListAppender<ILoggingEvent>() {
            override fun append(event: ILoggingEvent) {
                event.prepareForDeferredProcessing()
                super.append(event)
            }
        }

    init {
        appender.start()
        logger.addAppender(appender)
    }

    val events: List<ILoggingEvent> get() = appender.list.toList()

    fun events(level: Level): List<ILoggingEvent> = events.filter { it.level == level }

    override fun close() {
        logger.detachAppender(appender)
        appender.stop()
    }
}
