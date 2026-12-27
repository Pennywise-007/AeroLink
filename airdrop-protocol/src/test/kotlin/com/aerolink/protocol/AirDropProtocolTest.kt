package com.aerolink.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.zip.GZIPOutputStream
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class AirDropProtocolTest {

    @Test
    fun safeFileNameRejectsTraversalAndAppleDouble() {
        assertNull(SafeFileName.sanitize("../../../etc/passwd"))
        assertNull(SafeFileName.sanitize("._photo.jpg"))
        assertNull(SafeFileName.sanitize(".DS_Store"))
        assertNull(SafeFileName.sanitize("__MACOSX/._file"))
        assertEquals("photo.jpg", SafeFileName.sanitize("./photo.jpg"))
        assertEquals("report_final.pdf", SafeFileName.sanitize("sub/dir/report:final.pdf"))
        assertTrue(SafeFileName.isIgnorableMetadata("._IMG_0001.HEIC"))

        val existing = setOf("photo.jpg", "photo (1).jpg")
        assertEquals("photo (2).jpg", SafeFileName.uniqueName("photo.jpg") { it in existing })
    }

    @Test
    fun binaryPlistRoundTrip() {
        val original = linkedMapOf<String, Any?>(
            "SenderComputerName" to "iPhone XS",
            "SenderModelName" to "iPhone11,2",
            "Supports" to true,
            "Count" to 42L,
            "Data" to byteArrayOf(0x01, 0x02, 0x03, 0x7F),
            "Unicode" to "Héllo 東京",
            "Files" to listOf(
                linkedMapOf<String, Any?>(
                    "FileName" to "test.png",
                    "FileType" to "public.png",
                    "FileSize" to 123456L,
                ),
            ),
        )
        val encoded = BinaryPlist.encode(original)
        @Suppress("UNCHECKED_CAST")
        val decoded = BinaryPlist.decode(encoded) as Map<String, Any?>
        assertEquals("iPhone XS", decoded["SenderComputerName"])
        assertEquals("iPhone11,2", decoded["SenderModelName"])
        assertEquals(true, decoded["Supports"])
        assertEquals(42L, decoded["Count"])
        assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03, 0x7F), decoded["Data"] as ByteArray)
        assertEquals("Héllo 東京", decoded["Unicode"])
        val files = decoded["Files"] as List<*>
        assertEquals(1, files.size)
    }

    @Test(expected = AirDropProtocolException::class)
    fun binaryPlistRejectsCorruptHeader() {
        BinaryPlist.decode("not a plist at all padding bytes 12345678901234567890".toByteArray())
    }

    @Test
    fun dvZipRoundTripAndGzipFallback() {
        val compressible = "AeroLink AWDL AirDrop Test! ".repeat(5000).toByteArray(StandardCharsets.UTF_8)
        val encoded = DvZip.encode(compressible)
        assertTrue(encoded.size < compressible.size)
        assertArrayEquals(compressible, DvZip.decode(encoded, maxOutputBytes = 1024 * 1024))

        // Standard gzip fallback
        val gzOut = ByteArrayOutputStream()
        GZIPOutputStream(gzOut).use { it.write(compressible) }
        assertArrayEquals(compressible, DvZip.decode(gzOut.toByteArray(), maxOutputBytes = 1024 * 1024))
    }

    @Test(expected = AirDropProtocolException::class)
    fun dvZipRejectsOversizedPayload() {
        val data = ByteArray(4096) { 0x41 }
        val encoded = DvZip.encode(data)
        DvZip.decode(encoded, maxOutputBytes = 1024)
    }

    @Test
    fun cpioRoundTripSkipsMetadataAndTraversal() {
        val archive = CpioArchive.writeNewcToBytes(
            listOf(
                CpioArchive.Entry("./hello.txt", "world".toByteArray()),
                CpioArchive.Entry("./._hello.txt", "appledouble".toByteArray()),
                CpioArchive.Entry("../evil.txt", "bad".toByteArray()),
                CpioArchive.Entry("./nested/data.bin", byteArrayOf(1, 2, 3, 4)),
            ),
        )
        val extracted = linkedMapOf<String, ByteArray>()
        val count = CpioArchive.extract(ByteArrayInputStream(archive)) { name, _, stream ->
            extracted[name] = stream.readBytes()
        }
        assertEquals(2, count)
        assertEquals("world", String(extracted["hello.txt"]!!))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), extracted["data.bin"]!!)
        assertFalse(extracted.containsKey("evil.txt"))
        assertFalse(extracted.containsKey("._hello.txt"))
    }

    @Test
    fun tlsLoopbackDiscoverAskUploadMultiFileAndDecline() {
        val spool = Files.createTempDirectory("aerolink-spool").toFile()
        val saved = linkedMapOf<String, ByteArray>()
        var acceptNext = true
        var lastProposal: AskProposal? = null

        val sink = object : AirDropReceiveSink {
            override fun onAsk(proposal: AskProposal): Boolean {
                lastProposal = proposal
                return acceptNext
            }

            override fun availableUploadBudgetBytes(): Long = 16L * 1024L * 1024L

            override fun onSaveFile(
                transferId: String,
                sanitizedName: String,
                declaredSize: Long,
                data: InputStream,
                onBytesWritten: (Long) -> Unit,
            ): String {
                val bytes = data.readBytes()
                onBytesWritten(bytes.size.toLong())
                saved[sanitizedName] = bytes
                return sanitizedName
            }

            override fun onTransferProgress(transferId: String, fileName: String, bytesReceived: Long, totalBytes: Long?) {}
            override fun onTransferCompleted(transferId: String, savedFiles: List<String>) {}
            override fun onTransferFailed(transferId: String, reason: String) {}
        }

        val identity = AirDropIdentity.generate("AeroLink Test")
        val loopback = InetAddress.getByName("127.0.0.1")
        val server = AirDropHttpServer(
            receiverName = "iQOO Neo 11",
            identity = identity,
            bindAddress = loopback,
            port = 0,
            spoolDir = spool,
            sink = sink,
        )
        server.start()
        try {
            val port = server.boundPort
            val trustAll = arrayOf<TrustManager>(
                object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
                    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                },
            )
            val clientCtx = SSLContext.getInstance("TLS").apply {
                init(null, trustAll, SecureRandom())
            }

            // 1. /Discover
            val discoverResp = postTls(clientCtx, port, "/Discover", BinaryPlist.encode(emptyMap<String, Any?>()), "application/octet-stream")
            assertEquals(200, discoverResp.first)
            @Suppress("UNCHECKED_CAST")
            val discoverDict = BinaryPlist.decode(discoverResp.second) as Map<String, Any?>
            assertEquals("iQOO Neo 11", discoverDict["ReceiverComputerName"])

            // 2. /Ask (fresh TLS connection, mirroring sharingd) + /Upload on same conn
            val askBody = BinaryPlist.encode(
                linkedMapOf<String, Any?>(
                    "SenderComputerName" to "iPhone XS",
                    "SenderModelName" to "iPhone11,2",
                    "TransferID" to mapOf("id" to "tx-1"),
                    "Files" to listOf(
                        mapOf("FileName" to "note.txt", "FileType" to "public.plain-text", "FileSize" to 11L),
                        mapOf("FileName" to "pic.bin", "FileType" to "public.data", "FileSize" to 4L),
                    ),
                ),
            )
            val uploadArchive = DvZip.encode(
                CpioArchive.writeNewcToBytes(
                    listOf(
                        CpioArchive.Entry("./note.txt", "hello world".toByteArray()),
                        CpioArchive.Entry("./pic.bin", byteArrayOf(9, 8, 7, 6)),
                    ),
                ),
            )
            (clientCtx.socketFactory.createSocket("127.0.0.1", port) as SSLSocket).use { sock ->
                sock.startHandshake()
                writePost(sock.outputStream, "/Ask", askBody, "application/octet-stream")
                assertEquals(200, readStatusAndBody(sock.inputStream).first)

                writePost(sock.outputStream, "/Upload", uploadArchive, AirDropConstants.UPLOAD_CONTENT_TYPE)
                assertEquals(200, readStatusAndBody(sock.inputStream).first)
            }

            assertNotNull(lastProposal)
            assertEquals("iPhone XS", lastProposal!!.senderName)
            assertEquals("hello world", String(saved["note.txt"]!!))
            assertArrayEquals(byteArrayOf(9, 8, 7, 6), saved["pic.bin"]!!)

            // 3. Declined /Ask returns 403 and writes nothing
            acceptNext = false
            val declined = postTls(clientCtx, port, "/Ask", askBody, "application/octet-stream")
            assertEquals(403, declined.first)
            assertEquals(2, saved.size)

            // 4. Unasked /Upload returns 403
            val unasked = postTls(clientCtx, port, "/Upload", uploadArchive, AirDropConstants.UPLOAD_CONTENT_TYPE)
            assertEquals(403, unasked.first)
        } finally {
            server.close()
            spool.deleteRecursively()
        }
    }

    private fun postTls(
        ctx: SSLContext,
        port: Int,
        path: String,
        body: ByteArray,
        contentType: String,
    ): Pair<Int, ByteArray> {
        (ctx.socketFactory.createSocket("127.0.0.1", port) as SSLSocket).use { sock ->
            sock.startHandshake()
            writePost(sock.outputStream, path, body, contentType)
            return readStatusAndBody(sock.inputStream)
        }
    }

    private fun writePost(out: java.io.OutputStream, path: String, body: ByteArray, contentType: String) {
        val header = "POST $path HTTP/1.1\r\n" +
            "Host: 127.0.0.1\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${body.size}\r\n\r\n"
        out.write(header.toByteArray(StandardCharsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    private fun readStatusAndBody(input: InputStream): Pair<Int, ByteArray> {
        val headerBuf = ByteArrayOutputStream()
        var prev3 = 0
        var prev2 = 0
        var prev1 = 0
        while (true) {
            val b = input.read()
            if (b < 0) break
            headerBuf.write(b)
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) break
            prev3 = prev2
            prev2 = prev1
            prev1 = b
        }
        val headerText = headerBuf.toString(StandardCharsets.US_ASCII.name())
        val lines = headerText.split("\r\n")
        val status = lines.first().split(' ')[1].toInt()
        val len = lines.firstOrNull { it.lowercase().startsWith("content-length:") }
            ?.substringAfter(':')
            ?.trim()
            ?.toIntOrNull()
            ?: 0
        val body = ByteArray(len)
        var offset = 0
        while (offset < len) {
            val n = input.read(body, offset, len - offset)
            if (n < 0) break
            offset += n
        }
        return Pair(status, body)
    }
}
