package com.aerolink.protocol

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin streaming POSIX `newc` (070701 / 070702) and `odc` (070707) CPIO codec.
 * Designed for safe extraction of AirDrop uploads without buffering whole files in RAM.
 */
object CpioArchive {
    private const val MAGIC_NEWC = "070701"
    private const val MAGIC_NEWC_CRC = "070702"
    private const val MAGIC_ODC = "070707"
    private const val TRAILER = "TRAILER!!!"
    private const val S_IFMT = 0xF000
    private const val S_IFREG = 0x8000
    private const val S_IFDIR = 0x4000

    data class Entry(val name: String, val bytes: ByteArray, val isDir: Boolean = false)

    fun writeNewc(entries: List<Entry>, output: OutputStream) {
        var ino = 1L
        val mtime = System.currentTimeMillis() / 1000L
        for (entry in entries) {
            val cleanName = entry.name.trimStart('/')
            val nameBytes = cleanName.toByteArray(StandardCharsets.UTF_8) + byteArrayOf(0)
            val mode = if (entry.isDir) (S_IFDIR or 0x1ED) else (S_IFREG or 0x1A4)
            val size = if (entry.isDir) 0L else entry.bytes.size.toLong()
            writeNewcHeader(output, ino++, mode, size, mtime, nameBytes.size)
            output.write(nameBytes)
            pad4(output, 110 + nameBytes.size)
            if (!entry.isDir && entry.bytes.isNotEmpty()) {
                output.write(entry.bytes)
                pad4(output, entry.bytes.size)
            }
        }
        val trailerBytes = TRAILER.toByteArray(StandardCharsets.US_ASCII) + byteArrayOf(0)
        writeNewcHeader(output, 0, 0, 0, 0, trailerBytes.size)
        output.write(trailerBytes)
        pad4(output, 110 + trailerBytes.size)
    }

    /**
     * Streams CPIO entries to [onFile]. Only regular files passing [SafeFileName.sanitize]
     * are delivered; directories, symlinks, special files, and AppleDouble metadata are skipped.
     */
    fun extract(
        input: InputStream,
        maxMembers: Int = AirDropConstants.MAX_ARCHIVE_MEMBERS,
        maxTotalBytes: Long = AirDropConstants.DEFAULT_MAX_TRANSFER_BYTES,
        onFile: (sanitizedName: String, declaredSize: Long, dataStream: InputStream) -> Unit,
    ): Int {
        var membersSeen = 0
        var extracted = 0
        var totalPayload = 0L
        val magicBuf = ByteArray(6)

        while (true) {
            val mRead = readUpTo(input, magicBuf, 0, 6)
            if (mRead == 0) break
            if (mRead < 6) {
                throw AirDropProtocolException("Truncated CPIO header magic")
            }
            val magic = String(magicBuf, StandardCharsets.US_ASCII)
            val isNewc = magic == MAGIC_NEWC || magic == MAGIC_NEWC_CRC
            val isOdc = magic == MAGIC_ODC
            if (!isNewc && !isOdc) {
                // AirDrop archives may have 512-byte zero padding after TRAILER!!!
                if (magicBuf.all { it == 0.toByte() }) {
                    skipAll(input)
                    break
                }
                throw AirDropProtocolException("Unsupported CPIO magic: $magic")
            }

            membersSeen++
            if (membersSeen > maxMembers) {
                throw AirDropProtocolException("CPIO archive exceeds max member limit ($maxMembers)")
            }

            val mode: Int
            val fileSize: Long
            val nameSize: Int
            val headerLen: Int

            if (isNewc) {
                val rest = readExact(input, 104)
                val fields = String(rest, StandardCharsets.US_ASCII)
                mode = parseHex(fields.substring(8, 16)).toInt()
                fileSize = parseHex(fields.substring(48, 56))
                nameSize = parseHex(fields.substring(88, 96)).toInt()
                headerLen = 110
            } else {
                val rest = readExact(input, 70)
                val fields = String(rest, StandardCharsets.US_ASCII)
                mode = parseOctal(fields.substring(12, 18)).toInt()
                nameSize = parseOctal(fields.substring(53, 59)).toInt()
                fileSize = parseOctal(fields.substring(59, 70))
                headerLen = 76
            }

            if (nameSize <= 0 || nameSize > 4096) {
                throw AirDropProtocolException("Invalid CPIO name length: $nameSize")
            }
            if (fileSize < 0 || fileSize > maxTotalBytes - totalPayload) {
                throw AirDropProtocolException("CPIO entry size exceeds remaining receive budget")
            }

            val nameBytes = readExact(input, nameSize)
            if (isNewc) {
                skipPadding4(input, headerLen + nameSize)
            }
            val rawName = String(nameBytes, 0, (nameSize - 1).coerceAtLeast(0), StandardCharsets.UTF_8)
                .trimEnd('\u0000')
            if (rawName == TRAILER) {
                break
            }

            val isRegular = (mode and S_IFMT) == S_IFREG
            val sanitized = if (isRegular) SafeFileName.sanitize(rawName) else null

            if (sanitized != null && fileSize >= 0) {
                val bounded = BoundedInputStream(input, fileSize)
                onFile(sanitized, fileSize, bounded)
                // Ensure the full entry payload is consumed even if caller stopped early.
                bounded.drainRemaining()
                totalPayload += fileSize
                extracted++
            } else {
                skipExact(input, fileSize)
            }

            if (isNewc) {
                skipPadding4(input, fileSize.toInt())
            }
        }
        return extracted
    }

    fun writeNewcToBytes(entries: List<Entry>): ByteArray {
        val out = ByteArrayOutputStream()
        writeNewc(entries, out)
        return out.toByteArray()
    }

    private fun writeNewcHeader(
        out: OutputStream,
        ino: Long,
        mode: Int,
        fileSize: Long,
        mtime: Long,
        nameSize: Int,
    ) {
        val header = buildString(110) {
            append(MAGIC_NEWC)
            append(hex8(ino))
            append(hex8(mode.toLong()))
            append(hex8(0)) // uid
            append(hex8(0)) // gid
            append(hex8(1)) // nlink
            append(hex8(mtime))
            append(hex8(fileSize))
            append(hex8(3)) // devmajor
            append(hex8(0)) // devminor
            append(hex8(0)) // rdevmajor
            append(hex8(0)) // rdevminor
            append(hex8(nameSize.toLong()))
            append(hex8(0)) // check
        }
        out.write(header.toByteArray(StandardCharsets.US_ASCII))
    }

    private fun hex8(v: Long): String = "%08x".format(v and 0xFFFF_FFFFL)

    private fun parseHex(s: String): Long = try {
        s.toLong(16)
    } catch (e: NumberFormatException) {
        throw AirDropProtocolException("Invalid hex field in CPIO header: $s", e)
    }

    private fun parseOctal(s: String): Long = try {
        s.trim().toLong(8)
    } catch (e: NumberFormatException) {
        throw AirDropProtocolException("Invalid octal field in CPIO header: $s", e)
    }

    private fun pad4(out: OutputStream, count: Int) {
        val rem = count and 3
        if (rem != 0) {
            repeat(4 - rem) { out.write(0) }
        }
    }

    private fun skipPadding4(input: InputStream, count: Int) {
        val rem = count and 3
        if (rem != 0) {
            skipExact(input, (4 - rem).toLong())
        }
    }

    private fun readExact(input: InputStream, len: Int): ByteArray {
        val buf = ByteArray(len)
        val n = readUpTo(input, buf, 0, len)
        if (n < len) {
            throw AirDropProtocolException("Unexpected EOF in CPIO archive (wanted $len, got $n)")
        }
        return buf
    }

    private fun readUpTo(input: InputStream, buf: ByteArray, start: Int, len: Int): Int {
        var total = 0
        while (total < len) {
            val n = input.read(buf, start + total, len - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private fun skipExact(input: InputStream, bytes: Long) {
        var remaining = bytes
        val trash = ByteArray(8192)
        while (remaining > 0) {
            val n = input.read(trash, 0, minOf(remaining, trash.size.toLong()).toInt())
            if (n < 0) throw AirDropProtocolException("Unexpected EOF skipping CPIO entry payload")
            remaining -= n
        }
    }

    private fun skipAll(input: InputStream) {
        val trash = ByteArray(4096)
        while (input.read(trash) >= 0) {
            // discard trailing padding
        }
    }

    private class BoundedInputStream(
        private val delegate: InputStream,
        private var remaining: Long,
    ) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val b = delegate.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val want = minOf(len.toLong(), remaining).toInt()
            val n = delegate.read(b, off, want)
            if (n > 0) remaining -= n
            return n
        }

        fun drainRemaining() {
            val buf = ByteArray(4096)
            while (remaining > 0) {
                val n = read(buf, 0, minOf(remaining, buf.size.toLong()).toInt())
                if (n < 0) break
            }
        }
    }
}
