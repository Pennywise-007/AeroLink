package com.aerolink.protocol

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater

/**
 * Apple DVZip codec used in AirDrop `/Upload` bodies:
 * sequence of `[u32 BE header][payload]` frames over 64 KiB plain blocks.
 * If bit 31 (`0x8000_0000`) is set, the payload is raw (stored) bytes;
 * otherwise it is a zlib-compressed stream.
 * Also handles standard gzip streams (`1f 8b`) sent by legacy/reference peers.
 */
object DvZip {
    private const val BLOCK_SIZE = 1 shl 16 // 64 KiB
    private const val STORED_FLAG = 0x8000_0000L
    private const val LENGTH_MASK = 0x7FFF_FFFFL
    private const val GZIP_MAGIC_0: Byte = 0x1F
    private const val GZIP_MAGIC_1: Byte = 0x8B.toByte()

    fun encode(plain: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        encodeStream(ByteArrayInputStream(plain), out)
        return out.toByteArray()
    }

    fun encodeStream(input: InputStream, output: OutputStream) {
        val block = ByteArray(BLOCK_SIZE)
        val compressedBuf = ByteArray(BLOCK_SIZE + 128)
        while (true) {
            val read = readFull(input, block)
            if (read <= 0) break

            val deflater = Deflater(6, false)
            val zOut = ByteArrayOutputStream(read)
            try {
                deflater.setInput(block, 0, read)
                deflater.finish()
                while (!deflater.finished()) {
                    val n = deflater.deflate(compressedBuf)
                    if (n <= 0) break
                    zOut.write(compressedBuf, 0, n)
                }
            } finally {
                deflater.end()
            }
            val zBytes = zOut.toByteArray()
            if (zBytes.size < read) {
                writeU32BE(output, zBytes.size.toLong())
                output.write(zBytes)
            } else {
                writeU32BE(output, STORED_FLAG or read.toLong())
                output.write(block, 0, read)
            }
        }
    }

    /**
     * Decodes a DVZip or gzip stream into [output], enforcing [maxOutputBytes]
     * to guard against decompression bombs. Returns total decompressed bytes.
     */
    fun decodeStream(
        input: InputStream,
        output: OutputStream,
        maxOutputBytes: Long,
        onProgress: ((Long) -> Unit)? = null,
    ): Long {
        val buffered = BufferedInputStream(input, 16 * 1024)
        buffered.mark(2)
        val b0 = buffered.read()
        if (b0 == -1) return 0L
        val b1 = buffered.read()
        buffered.reset()

        // Legacy gzip fallback (magic 1f 8b)
        if (b0.toByte() == GZIP_MAGIC_0 && b1 != -1 && b1.toByte() == GZIP_MAGIC_1) {
            return decodeGzip(buffered, output, maxOutputBytes, onProgress)
        }

        val header = ByteArray(4)
        var totalOut = 0L
        val outBuf = ByteArray(16 * 1024)

        while (true) {
            val hRead = readUpTo(buffered, header, 0, 4)
            if (hRead == 0) break
            if (hRead < 4) {
                throw AirDropProtocolException("Truncated DVZip frame header ($hRead bytes)")
            }
            val word = readU32BE(header)
            val isStored = (word and STORED_FLAG) != 0L
            val chunkLen = word and LENGTH_MASK
            if (chunkLen == 0L || chunkLen > BLOCK_SIZE * 2L) {
                throw AirDropProtocolException("Invalid DVZip chunk length: $chunkLen")
            }

            if (isStored) {
                var remaining = chunkLen
                while (remaining > 0) {
                    val want = minOf(remaining, outBuf.size.toLong()).toInt()
                    val n = buffered.read(outBuf, 0, want)
                    if (n < 0) throw AirDropProtocolException("Truncated stored DVZip chunk")
                    totalOut = checkAndAdd(totalOut, n.toLong(), maxOutputBytes)
                    output.write(outBuf, 0, n)
                    remaining -= n
                }
            } else {
                val zBytes = ByteArray(chunkLen.toInt())
                val n = readUpTo(buffered, zBytes, 0, zBytes.size)
                if (n < zBytes.size) {
                    throw AirDropProtocolException("Truncated compressed DVZip chunk")
                }
                val inflater = Inflater(false)
                try {
                    inflater.setInput(zBytes)
                    while (!inflater.finished()) {
                        val produced = inflater.inflate(outBuf)
                        if (produced > 0) {
                            totalOut = checkAndAdd(totalOut, produced.toLong(), maxOutputBytes)
                            output.write(outBuf, 0, produced)
                        } else if (inflater.needsInput() || inflater.needsDictionary()) {
                            throw AirDropProtocolException("Incomplete zlib stream in DVZip chunk")
                        }
                    }
                } catch (e: DataFormatException) {
                    throw AirDropProtocolException("Corrupt zlib data in DVZip chunk", e)
                } finally {
                    inflater.end()
                }
            }
            onProgress?.invoke(totalOut)
        }
        return totalOut
    }

    fun decode(bytes: ByteArray, maxOutputBytes: Long = 64L * 1024L * 1024L): ByteArray {
        val out = ByteArrayOutputStream()
        decodeStream(ByteArrayInputStream(bytes), out, maxOutputBytes)
        return out.toByteArray()
    }

    private fun decodeGzip(
        input: InputStream,
        output: OutputStream,
        maxOutputBytes: Long,
        onProgress: ((Long) -> Unit)?,
    ): Long {
        var totalOut = 0L
        val buf = ByteArray(16 * 1024)
        try {
            GZIPInputStream(input).use { gzip ->
                while (true) {
                    val n = gzip.read(buf)
                    if (n < 0) break
                    totalOut = checkAndAdd(totalOut, n.toLong(), maxOutputBytes)
                    output.write(buf, 0, n)
                    onProgress?.invoke(totalOut)
                }
            }
        } catch (e: EOFException) {
            throw AirDropProtocolException("Truncated gzip body", e)
        } catch (e: java.util.zip.ZipException) {
            throw AirDropProtocolException("Corrupt gzip body", e)
        }
        return totalOut
    }

    private fun checkAndAdd(current: Long, delta: Long, limit: Long): Long {
        if (delta > limit - current) {
            throw AirDropProtocolException("Decompressed payload exceeds byte limit ($limit)")
        }
        return current + delta
    }

    private fun readFull(input: InputStream, buf: ByteArray): Int {
        var offset = 0
        while (offset < buf.size) {
            val n = input.read(buf, offset, buf.size - offset)
            if (n < 0) break
            offset += n
        }
        return offset
    }

    private fun readUpTo(input: InputStream, buf: ByteArray, start: Int, len: Int): Int {
        var offset = 0
        while (offset < len) {
            val n = input.read(buf, start + offset, len - offset)
            if (n < 0) break
            offset += n
        }
        return offset
    }

    private fun readU32BE(b: ByteArray): Long =
        ((b[0].toLong() and 0xFFL) shl 24) or
            ((b[1].toLong() and 0xFFL) shl 16) or
            ((b[2].toLong() and 0xFFL) shl 8) or
            (b[3].toLong() and 0xFFL)

    private fun writeU32BE(out: OutputStream, value: Long) {
        out.write(((value ushr 24) and 0xFFL).toInt())
        out.write(((value ushr 16) and 0xFFL).toInt())
        out.write(((value ushr 8) and 0xFFL).toInt())
        out.write((value and 0xFFL).toInt())
    }
}
