package com.aerolink.protocol

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Minimal, strict HTTP/1.1 framing helper for AirDrop `/Discover`, `/Ask`, `/Upload`.
 */
object AirDropHttp {
    private const val MAX_HEADER_LINE = 8192
    private const val MAX_HEADERS = 100

    data class RequestHead(
        val method: String,
        val path: String,
        val version: String,
        val headers: Map<String, String>,
    ) {
        val contentLength: Long? get() = headers["content-length"]?.toLongOrNull()
        val isChunked: Boolean
            get() = headers["transfer-encoding"]?.lowercase()?.contains("chunked") == true
        val expectContinue: Boolean
            get() = headers["expect"]?.lowercase()?.contains("100-continue") == true
        val wantsClose: Boolean
            get() = headers["connection"]?.lowercase() == "close" || version == "HTTP/1.0"
        val contentType: String
            get() = headers["content-type"]?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    }

    fun readHead(input: InputStream): RequestHead? {
        val requestLine = readLine(input) ?: return null
        if (requestLine.isEmpty()) return null

        val parts = requestLine.split(' ')
        if (parts.size < 3) {
            throw AirDropProtocolException("Malformed HTTP request line: $requestLine")
        }
        val method = parts[0]
        val rawPath = parts[1].substringBefore('?')
        val version = parts[2]

        val headers = LinkedHashMap<String, String>()
        var count = 0
        while (true) {
            val line = readLine(input) ?: throw AirDropProtocolException("Unexpected EOF reading HTTP headers")
            if (line.isEmpty()) break
            count++
            if (count > MAX_HEADERS) {
                throw AirDropProtocolException("Too many HTTP headers")
            }
            val colon = line.indexOf(':')
            if (colon <= 0) {
                throw AirDropProtocolException("Malformed HTTP header line")
            }
            val key = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            headers[key] = value
        }
        return RequestHead(method, rawPath, version, headers)
    }

    fun readBodyToBytes(input: InputStream, head: RequestHead, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        readBodyToStream(input, head, out, maxBytes)
        return out.toByteArray()
    }

    fun readBodyToStream(
        input: InputStream,
        head: RequestHead,
        output: OutputStream,
        maxBytes: Long,
        onProgress: ((received: Long, total: Long?) -> Unit)? = null,
    ): Long {
        if (head.isChunked) {
            var total = 0L
            val buf = ByteArray(16 * 1024)
            while (true) {
                val sizeLine = readLine(input)
                    ?: throw AirDropProtocolException("Unexpected EOF reading chunk size")
                val chunkSize = sizeLine.substringBefore(';').trim().toLongOrNull(16)
                    ?: throw AirDropProtocolException("Invalid HTTP chunk size: $sizeLine")
                if (chunkSize < 0) throw AirDropProtocolException("Negative HTTP chunk size")
                if (chunkSize == 0L) {
                    // Consume trailing headers up to empty line.
                    while (true) {
                        val t = readLine(input) ?: break
                        if (t.isEmpty()) break
                    }
                    break
                }
                if (chunkSize > maxBytes - total) {
                    throw AirDropProtocolException("Request body exceeds size limit ($maxBytes bytes)")
                }
                var remaining = chunkSize
                while (remaining > 0) {
                    val want = minOf(remaining, buf.size.toLong()).toInt()
                    val n = input.read(buf, 0, want)
                    if (n < 0) throw AirDropProtocolException("Unexpected EOF in chunked body")
                    output.write(buf, 0, n)
                    remaining -= n
                    total += n
                    onProgress?.invoke(total, null)
                }
                val crlf = readLine(input)
                if (crlf == null || crlf.isNotEmpty()) {
                    throw AirDropProtocolException("Missing CRLF after HTTP chunk")
                }
            }
            return total
        }

        val length = head.contentLength ?: 0L
        if (length < 0 || length > maxBytes) {
            throw AirDropProtocolException("Content-Length ($length) exceeds limit ($maxBytes)")
        }
        var total = 0L
        val buf = ByteArray(16 * 1024)
        while (total < length) {
            val want = minOf(length - total, buf.size.toLong()).toInt()
            val n = input.read(buf, 0, want)
            if (n < 0) throw AirDropProtocolException("Truncated HTTP body (expected $length, got $total)")
            output.write(buf, 0, n)
            total += n
            onProgress?.invoke(total, length)
        }
        return total
    }

    fun writeContinue(output: OutputStream) {
        output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
        output.flush()
    }

    fun writeResponse(
        output: OutputStream,
        statusCode: Int,
        reason: String,
        body: ByteArray = ByteArray(0),
        contentType: String = "application/octet-stream",
        closeConnection: Boolean = false,
    ) {
        val header = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
            if (body.isNotEmpty()) {
                append("Content-Type: ").append(contentType).append("\r\n")
            }
            append("Content-Length: ").append(body.size).append("\r\n")
            if (closeConnection) {
                append("Connection: close\r\n")
            }
            append("\r\n")
        }
        output.write(header.toByteArray(StandardCharsets.US_ASCII))
        if (body.isNotEmpty()) {
            output.write(body)
        }
        output.flush()
    }

    private fun readLine(input: InputStream): String? {
        val out = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (out.size() == 0) null else out.toString(StandardCharsets.US_ASCII.name())
            }
            if (b == '\n'.code) {
                val bytes = out.toByteArray()
                val end = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) {
                    bytes.size - 1
                } else {
                    bytes.size
                }
                return String(bytes, 0, end, StandardCharsets.US_ASCII)
            }
            if (out.size() >= MAX_HEADER_LINE) {
                throw AirDropProtocolException("HTTP header line too long")
            }
            out.write(b)
        }
    }
}
