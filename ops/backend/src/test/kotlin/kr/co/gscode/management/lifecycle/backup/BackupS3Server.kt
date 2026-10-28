package kr.co.gscode.management.lifecycle.backup

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap

/** AWS SDK가 실제 HTTP로 보낸 본문·메타데이터·조건부 쓰기를 검증하는 로컬 S3 대역. */
class BackupS3Server : AutoCloseable {
    data class Stored(
        val bytes: ByteArray,
        val eventId: String?,
        val encryption: String?,
        val kmsKey: String?,
    )

    val objects = ConcurrentHashMap<String, Stored>()
    val tags = ConcurrentHashMap<String, String>()
    var failUploads = false
    var failHeads = false
    var puts = 0
    var deletes = 0
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange -> exchange.use { respond(it) } }
            start()
        }
    val endpoint = "http://127.0.0.1:${server.address.port}"

    private fun respond(exchange: HttpExchange) {
        val key = exchange.requestURI.path.removePrefix("/backups/")
        val tagging = exchange.requestURI.rawQuery?.contains("tagging") == true
        when {
            exchange.requestMethod == "HEAD" -> {
                if (failHeads) return exchange.sendResponseHeaders(403, -1)
                val value = objects[key] ?: return exchange.sendResponseHeaders(404, -1)
                exchange.responseHeaders.set("Content-Length", value.bytes.size.toString())
                value.eventId?.let { exchange.responseHeaders.set("x-amz-meta-started-event-id", it) }
                exchange.sendResponseHeaders(200, -1)
            }
            exchange.requestMethod == "GET" && tagging -> xml(exchange, tags[key] ?: "<Tagging><TagSet/></Tagging>")
            exchange.requestMethod == "GET" -> {
                val prefix =
                    exchange.requestURI.rawQuery
                        .split('&')
                        .firstOrNull { it.startsWith("prefix=") }
                        ?.substringAfter('=')
                        ?.let { java.net.URLDecoder.decode(it, Charsets.UTF_8) }
                        .orEmpty()
                val contents = objects.keys.filter { it.startsWith(prefix) }.joinToString("") { "<Contents><Key>$it</Key></Contents>" }
                xml(exchange, "<ListBucketResult><IsTruncated>false</IsTruncated>$contents</ListBucketResult>")
            }
            exchange.requestMethod == "PUT" && tagging -> {
                tags[key] = exchange.requestBody.readAllBytes().toString(Charsets.UTF_8)
                exchange.sendResponseHeaders(200, -1)
            }
            exchange.requestMethod == "PUT" -> {
                if (failUploads) return exchange.sendResponseHeaders(403, -1)
                if (exchange.requestHeaders.getFirst("If-None-Match") == "*" && objects.containsKey(key)) {
                    return exchange.sendResponseHeaders(412, -1)
                }
                objects[key] =
                    Stored(
                        exchange.requestBody.readAllBytes(),
                        exchange.requestHeaders.getFirst("x-amz-meta-started-event-id"),
                        exchange.requestHeaders.getFirst("x-amz-server-side-encryption"),
                        exchange.requestHeaders.getFirst("x-amz-server-side-encryption-aws-kms-key-id"),
                    )
                puts++
                exchange.responseHeaders.set("ETag", "\"test-etag\"")
                exchange.sendResponseHeaders(200, -1)
            }
            exchange.requestMethod == "DELETE" -> {
                deletes++
                objects.remove(key)
                exchange.sendResponseHeaders(204, -1)
            }
            else -> exchange.sendResponseHeaders(405, -1)
        }
    }

    private fun xml(
        exchange: HttpExchange,
        xml: String,
    ) {
        val body = xml.toByteArray()
        exchange.responseHeaders.set("Content-Type", "application/xml")
        exchange.sendResponseHeaders(200, body.size.toLong())
        exchange.responseBody.write(body)
    }

    override fun close() = server.stop(0)
}
