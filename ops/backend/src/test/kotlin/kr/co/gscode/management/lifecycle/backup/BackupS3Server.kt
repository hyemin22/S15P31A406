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
    val previousVersions = ConcurrentHashMap<String, List<String>>()
    var failDeletes = false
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
        when {
            exchange.requestMethod == "GET" &&
                exchange.requestURI.rawQuery
                    .orEmpty()
                    .split('&')
                    .any { it.substringBefore('=') == "versions" } -> {
                val prefix =
                    exchange.requestURI.rawQuery
                        .split('&')
                        .firstOrNull { it.startsWith("prefix=") }
                        ?.substringAfter('=')
                        ?.let { java.net.URLDecoder.decode(it, Charsets.UTF_8) }
                        .orEmpty()
                val versions =
                    (objects.keys + previousVersions.keys).filter { it.startsWith(prefix) }.joinToString("") { name ->
                        val ids = previousVersions[name].orEmpty() + if (objects.containsKey(name)) listOf("current") else emptyList()
                        ids.joinToString(
                            "",
                        ) { "<Version><Key>$name</Key><VersionId>$it</VersionId><IsLatest>${it == "current"}</IsLatest></Version>" }
                    }
                xml(exchange, "<ListVersionsResult><IsTruncated>false</IsTruncated>$versions</ListVersionsResult>")
            }
            exchange.requestMethod == "POST" &&
                exchange.requestURI.rawQuery
                    .orEmpty()
                    .startsWith("delete") -> {
                val body = exchange.requestBody.bufferedReader().readText()
                val entries = Regex("<Object>(.*?)</Object>").findAll(body).map { it.groupValues[1] }.toList()
                val result =
                    entries.joinToString("") { entry ->
                        val name = checkNotNull(Regex("<Key>(.*?)</Key>").find(entry)).groupValues[1]
                        val version = Regex("<VersionId>(.*?)</VersionId>").find(entry)?.groupValues?.get(1)
                        if (failDeletes) {
                            "<Error><Key>$name</Key><Code>AccessDenied</Code></Error>"
                        } else {
                            if (version == "current") objects.remove(name)
                            previousVersions.computeIfPresent(name) { _, values -> values.filter { it != version } }
                            deletes++
                            "<Deleted><Key>$name</Key></Deleted>"
                        }
                    }
                xml(exchange, "<DeleteResult>$result</DeleteResult>")
            }
            exchange.requestMethod == "HEAD" -> {
                if (failHeads) return exchange.sendResponseHeaders(403, -1)
                val value = objects[key] ?: return exchange.sendResponseHeaders(404, -1)
                exchange.responseHeaders.set("Content-Length", value.bytes.size.toString())
                value.eventId?.let { exchange.responseHeaders.set("x-amz-meta-started-event-id", it) }
                exchange.sendResponseHeaders(200, -1)
            }
            // 목록 조회(ListObjectsV2)가 아니면 객체 받기(GetObject)다.
            exchange.requestMethod == "GET" && "list-type" !in exchange.requestURI.rawQuery.orEmpty() -> {
                val value = objects[key] ?: return exchange.sendResponseHeaders(404, -1)
                exchange.sendResponseHeaders(200, value.bytes.size.toLong())
                exchange.responseBody.write(value.bytes)
            }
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
