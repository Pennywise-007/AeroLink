package com.aerolink.protocol

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin Apple binary property list (`bplist00`) encoder and decoder.
 * Supports null, Boolean, Integer (Long/BigInt low 64), Double, ByteArray (data),
 * String (ASCII / UTF-16BE), List (array), and Map<String, Any?> (dictionary).
 */
object BinaryPlist {
    private val MAGIC = "bplist00".toByteArray(StandardCharsets.US_ASCII)
    private const val TRAILER_SIZE = 32
    private const val MAX_OBJECTS = 65_536
    private const val MAX_DEPTH = 64

    fun encode(root: Any?): ByteArray {
        val objects = ArrayList<Any?>()
        val objectIndex = HashMap<Int, Int>()

        // Flatten object graph with deduplication only for exact keys/strings to keep encoding simple and cycle-safe.
        val stringPool = HashMap<String, Int>()
        fun collect(value: Any?, depth: Int): Int {
            if (depth > MAX_DEPTH) {
                throw AirDropProtocolException("bplist nesting exceeds max depth")
            }
            when (value) {
                is String -> {
                    stringPool[value]?.let { return it }
                    val idx = objects.size
                    objects.add(value)
                    stringPool[value] = idx
                    return idx
                }
                is List<*> -> {
                    val idx = objects.size
                    objects.add(null) // placeholder
                    val childIndices = IntArray(value.size) { collect(value[it], depth + 1) }
                    objects[idx] = EncodedArray(childIndices)
                    objectIndex[idx] = idx
                    return idx
                }
                is Map<*, *> -> {
                    val idx = objects.size
                    objects.add(null) // placeholder
                    val keys = ArrayList<Int>(value.size)
                    val vals = ArrayList<Int>(value.size)
                    for ((k, v) in value) {
                        val keyStr = k as? String
                            ?: throw AirDropProtocolException("bplist dictionary key must be String")
                        keys.add(collect(keyStr, depth + 1))
                        vals.add(collect(v, depth + 1))
                    }
                    objects[idx] = EncodedDict(keys.toIntArray(), vals.toIntArray())
                    return idx
                }
                null, is Boolean, is Byte, is Short, is Int, is Long, is Float, is Double, is ByteArray -> {
                    val idx = objects.size
                    objects.add(value)
                    return idx
                }
                else -> throw AirDropProtocolException("Unsupported bplist value type: ${value::class.java.name}")
            }
        }

        val rootIndex = collect(root, 0)
        val objRefSize = bytesNeeded(objects.size.toLong().coerceAtLeast(1))

        val out = ByteArrayOutputStream()
        out.write(MAGIC)
        val offsets = LongArray(objects.size)

        for (i in objects.indices) {
            offsets[i] = out.size().toLong()
            writeObject(out, objects[i], objRefSize)
        }

        val offsetTableOffset = out.size().toLong()
        val offsetIntSize = bytesNeeded(offsetTableOffset.coerceAtLeast(1))
        for (offset in offsets) {
            writeUnsigned(out, offset, offsetIntSize)
        }

        // 32-byte trailer: 6 unused bytes, offsetIntSize, objRefSize, numObjects(8), topObject(8), offsetTableOffset(8)
        out.write(ByteArray(6))
        out.write(offsetIntSize)
        out.write(objRefSize)
        writeLongBE(out, objects.size.toLong())
        writeLongBE(out, rootIndex.toLong())
        writeLongBE(out, offsetTableOffset)
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): Any? {
        if (bytes.size < MAGIC.size + TRAILER_SIZE) {
            throw AirDropProtocolException("bplist too short (${bytes.size} bytes)")
        }
        for (i in MAGIC.indices) {
            if (bytes[i] != MAGIC[i]) {
                throw AirDropProtocolException("Invalid bplist00 magic header")
            }
        }
        val trailerStart = bytes.size - TRAILER_SIZE
        val offsetIntSize = bytes[trailerStart + 6].toInt() and 0xFF
        val objRefSize = bytes[trailerStart + 7].toInt() and 0xFF
        val numObjects = readLongBE(bytes, trailerStart + 8)
        val topObject = readLongBE(bytes, trailerStart + 16)
        val offsetTableOffset = readLongBE(bytes, trailerStart + 24)

        if (offsetIntSize !in 1..8 || objRefSize !in 1..8) {
            throw AirDropProtocolException("Invalid bplist trailer integer sizes")
        }
        if (numObjects <= 0 || numObjects > MAX_OBJECTS) {
            throw AirDropProtocolException("Invalid bplist object count: $numObjects")
        }
        if (topObject < 0 || topObject >= numObjects) {
            throw AirDropProtocolException("Invalid bplist top object index: $topObject")
        }
        val tableBytes = numObjects * offsetIntSize.toLong()
        if (offsetTableOffset < MAGIC.size || offsetTableOffset + tableBytes > trailerStart) {
            throw AirDropProtocolException("Invalid bplist offset table bounds")
        }

        val offsets = LongArray(numObjects.toInt()) { i ->
            readUnsigned(bytes, (offsetTableOffset + i * offsetIntSize).toInt(), offsetIntSize)
        }

        val visiting = BooleanArray(numObjects.toInt())

        fun readObject(index: Int, depth: Int): Any? {
            if (depth > MAX_DEPTH) {
                throw AirDropProtocolException("bplist exceeds maximum nesting depth")
            }
            if (index !in offsets.indices) {
                throw AirDropProtocolException("bplist object ref out of range: $index")
            }
            if (visiting[index]) {
                throw AirDropProtocolException("bplist contains cycle at object $index")
            }
            val pos = offsets[index].toInt()
            if (pos < MAGIC.size || pos >= offsetTableOffset) {
                throw AirDropProtocolException("bplist object offset out of range: $pos")
            }
            visiting[index] = true
            try {
                val marker = bytes[pos].toInt() and 0xFF
                val type = marker ushr 4
                val info = marker and 0x0F

                return when (type) {
                    0x0 -> when (info) {
                        0x0 -> null
                        0x8 -> false
                        0x9 -> true
                        0xF -> null // fill byte
                        else -> throw AirDropProtocolException("Unsupported bplist singleton: 0x${marker.toString(16)}")
                    }
                    0x1 -> { // int
                        val len = 1 shl info
                        if (len > 16 || pos + 1 + len > offsetTableOffset) {
                            throw AirDropProtocolException("Invalid bplist int length: $len")
                        }
                        if (len == 16) {
                            // 128-bit signed integer; keep lower 64 bits (standard AirDrop sizes fit in Long)
                            readLongBE(bytes, pos + 9)
                        } else {
                            readUnsigned(bytes, pos + 1, len)
                        }
                    }
                    0x2 -> { // real
                        val len = 1 shl info
                        if (pos + 1 + len > offsetTableOffset) {
                            throw AirDropProtocolException("Invalid bplist real length: $len")
                        }
                        when (len) {
                            4 -> ByteBuffer.wrap(bytes, pos + 1, 4).float.toDouble()
                            8 -> ByteBuffer.wrap(bytes, pos + 1, 8).double
                            else -> throw AirDropProtocolException("Unsupported bplist real size: $len")
                        }
                    }
                    0x3 -> { // date (CoreData epoch seconds as 8-byte float)
                        if (info != 3 || pos + 9 > offsetTableOffset) {
                            throw AirDropProtocolException("Invalid bplist date")
                        }
                        ByteBuffer.wrap(bytes, pos + 1, 8).double
                    }
                    0x4 -> { // data
                        val (count, dataStart) = readLength(bytes, pos, info, offsetTableOffset)
                        if (count < 0 || dataStart + count > offsetTableOffset) {
                            throw AirDropProtocolException("Invalid bplist data bounds")
                        }
                        bytes.copyOfRange(dataStart, dataStart + count.toInt())
                    }
                    0x5 -> { // ASCII string
                        val (count, dataStart) = readLength(bytes, pos, info, offsetTableOffset)
                        if (count < 0 || dataStart + count > offsetTableOffset) {
                            throw AirDropProtocolException("Invalid bplist ASCII string bounds")
                        }
                        String(bytes, dataStart, count.toInt(), StandardCharsets.US_ASCII)
                    }
                    0x6 -> { // UTF-16BE string
                        val (count, dataStart) = readLength(bytes, pos, info, offsetTableOffset)
                        val byteCount = count * 2L
                        if (count < 0 || dataStart + byteCount > offsetTableOffset) {
                            throw AirDropProtocolException("Invalid bplist UTF-16 string bounds")
                        }
                        String(bytes, dataStart, byteCount.toInt(), StandardCharsets.UTF_16BE)
                    }
                    0x8 -> { // UID
                        val len = info + 1
                        if (len > 8 || pos + 1 + len > offsetTableOffset) {
                            throw AirDropProtocolException("Invalid bplist UID length: $len")
                        }
                        readUnsigned(bytes, pos + 1, len)
                    }
                    0xA -> { // array
                        val (count, dataStart) = readLength(bytes, pos, info, offsetTableOffset)
                        val total = count * objRefSize.toLong()
                        if (count < 0 || count > MAX_OBJECTS || dataStart + total > offsetTableOffset) {
                            throw AirDropProtocolException("Invalid bplist array bounds")
                        }
                        val list = ArrayList<Any?>(count.toInt())
                        for (i in 0 until count.toInt()) {
                            val ref = readUnsigned(bytes, dataStart + i * objRefSize, objRefSize).toInt()
                            list.add(readObject(ref, depth + 1))
                        }
                        list
                    }
                    0xD -> { // dictionary
                        val (count, dataStart) = readLength(bytes, pos, info, offsetTableOffset)
                        val total = count * objRefSize.toLong() * 2L
                        if (count < 0 || count > MAX_OBJECTS || dataStart + total > offsetTableOffset) {
                            throw AirDropProtocolException("Invalid bplist dict bounds")
                        }
                        val map = LinkedHashMap<String, Any?>(count.toInt())
                        val valsStart = dataStart + (count * objRefSize).toInt()
                        for (i in 0 until count.toInt()) {
                            val kRef = readUnsigned(bytes, dataStart + i * objRefSize, objRefSize).toInt()
                            val vRef = readUnsigned(bytes, valsStart + i * objRefSize, objRefSize).toInt()
                            val key = readObject(kRef, depth + 1) as? String
                                ?: throw AirDropProtocolException("bplist dict key is not a string")
                            map[key] = readObject(vRef, depth + 1)
                        }
                        map
                    }
                    else -> throw AirDropProtocolException("Unsupported bplist marker: 0x${marker.toString(16)}")
                }
            } finally {
                visiting[index] = false
            }
        }

        return readObject(topObject.toInt(), 0)
    }

    private data class EncodedArray(val refs: IntArray)
    private data class EncodedDict(val keys: IntArray, val values: IntArray)

    private fun writeObject(out: ByteArrayOutputStream, obj: Any?, objRefSize: Int) {
        when (obj) {
            null -> out.write(0x00)
            false -> out.write(0x08)
            true -> out.write(0x09)
            is Byte -> writeIntObject(out, obj.toLong())
            is Short -> writeIntObject(out, obj.toLong())
            is Int -> writeIntObject(out, obj.toLong())
            is Long -> writeIntObject(out, obj)
            is Float -> {
                out.write(0x22)
                out.write(ByteBuffer.allocate(4).putFloat(obj).array())
            }
            is Double -> {
                out.write(0x23)
                out.write(ByteBuffer.allocate(8).putDouble(obj).array())
            }
            is ByteArray -> {
                writeLengthHeader(out, 0x40, obj.size)
                out.write(obj)
            }
            is String -> {
                val isAscii = obj.all { it.code in 0..0x7F }
                if (isAscii) {
                    writeLengthHeader(out, 0x50, obj.length)
                    out.write(obj.toByteArray(StandardCharsets.US_ASCII))
                } else {
                    writeLengthHeader(out, 0x60, obj.length)
                    out.write(obj.toByteArray(StandardCharsets.UTF_16BE))
                }
            }
            is EncodedArray -> {
                writeLengthHeader(out, 0xA0, obj.refs.size)
                for (ref in obj.refs) writeUnsigned(out, ref.toLong(), objRefSize)
            }
            is EncodedDict -> {
                writeLengthHeader(out, 0xD0, obj.keys.size)
                for (ref in obj.keys) writeUnsigned(out, ref.toLong(), objRefSize)
                for (ref in obj.values) writeUnsigned(out, ref.toLong(), objRefSize)
            }
            else -> throw AirDropProtocolException("Cannot encode bplist object: ${obj::class.java.name}")
        }
    }

    private fun writeIntObject(out: ByteArrayOutputStream, value: Long) {
        when {
            value in 0..0xFF -> {
                out.write(0x10)
                out.write(value.toInt() and 0xFF)
            }
            value in 0..0xFFFF -> {
                out.write(0x11)
                writeUnsigned(out, value, 2)
            }
            value in 0..0xFFFFFFFFL -> {
                out.write(0x12)
                writeUnsigned(out, value, 4)
            }
            else -> {
                out.write(0x13)
                writeLongBE(out, value)
            }
        }
    }

    private fun writeLengthHeader(out: ByteArrayOutputStream, baseType: Int, count: Int) {
        if (count < 15) {
            out.write(baseType or count)
        } else {
            out.write(baseType or 0x0F)
            writeIntObject(out, count.toLong())
        }
    }

    private fun readLength(bytes: ByteArray, pos: Int, info: Int, limit: Long): Pair<Long, Int> {
        if (info < 15) return Pair(info.toLong(), pos + 1)
        val intPos = pos + 1
        if (intPos >= limit) {
            throw AirDropProtocolException("Truncated bplist extended length")
        }
        val marker = bytes[intPos].toInt() and 0xFF
        if ((marker ushr 4) != 0x1) {
            throw AirDropProtocolException("bplist extended length is not an integer")
        }
        val lenBytes = 1 shl (marker and 0x0F)
        if (lenBytes > 8 || intPos + 1 + lenBytes > limit) {
            throw AirDropProtocolException("Invalid bplist extended length size")
        }
        val value = readUnsigned(bytes, intPos + 1, lenBytes)
        return Pair(value, intPos + 1 + lenBytes)
    }

    private fun bytesNeeded(maxValue: Long): Int = when {
        maxValue <= 0xFFL -> 1
        maxValue <= 0xFFFFL -> 2
        maxValue <= 0xFFFFFFFFL -> 4
        else -> 8
    }

    private fun writeUnsigned(out: ByteArrayOutputStream, value: Long, width: Int) {
        for (shift in (width - 1) downTo 0) {
            out.write(((value ushr (shift * 8)) and 0xFFL).toInt())
        }
    }

    private fun writeLongBE(out: ByteArrayOutputStream, value: Long) = writeUnsigned(out, value, 8)

    private fun readUnsigned(bytes: ByteArray, offset: Int, width: Int): Long {
        var result = 0L
        for (i in 0 until width) {
            result = (result shl 8) or (bytes[offset + i].toLong() and 0xFFL)
        }
        return result
    }

    private fun readLongBE(bytes: ByteArray, offset: Int): Long = readUnsigned(bytes, offset, 8)
}
