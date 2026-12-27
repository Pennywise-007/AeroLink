package com.aerolink.discovery

import com.aerolink.protocol.AirDropConstants
import java.security.SecureRandom

enum class BleAdvertArm(val label: String, val versionByte: Byte) {
    /** Published 2019/2020 Continuity type 0x05 shape (compatible with iPhone XS / iOS 12–18+). */
    LEGACY_V1("Legacy v1 (iOS 12+)", 0x01),

    /** Aug-2025 variant observed on newer iOS builds. */
    V2("V2 (iOS 18.6+)", 0x02),

    /** OS 26 shape with leading 0x40 byte and 3-byte correlation tag. */
    OS26("OS 26 (tag + v3)", 0x03),
}

/**
 * Builds the 20-byte Apple Continuity manufacturer-specific payload for company ID `0x004C`:
 * `[0x05, 0x12, <18 body bytes>]`.
 */
object BleAdvertPayload {
    fun build(
        arm: BleAdvertArm = BleAdvertArm.LEGACY_V1,
        contactHashes: ByteArray = ByteArray(8),
        authTag: ByteArray? = null,
    ): ByteArray {
        require(contactHashes.size == 8) { "contactHashes must be exactly 8 bytes" }
        val body = ByteArray(AirDropConstants.BLE_AIRDROP_BODY_LENGTH)
        when (arm) {
            BleAdvertArm.OS26 -> {
                val tag = authTag ?: ByteArray(3).also { SecureRandom().nextBytes(it) }
                require(tag.size == 3) { "authTag must be exactly 3 bytes" }
                body[0] = 0x40
                System.arraycopy(tag, 0, body, 1, 3)
                // bytes 4..7 remain 0x00
                body[8] = arm.versionByte
                System.arraycopy(contactHashes, 0, body, 9, 8)
                body[17] = 0x00
            }
            BleAdvertArm.V2, BleAdvertArm.LEGACY_V1 -> {
                // bytes 0..7 remain 0x00
                body[8] = arm.versionByte
                System.arraycopy(contactHashes, 0, body, 9, 8)
                body[17] = 0x00
            }
        }
        return ByteArray(2 + body.size).apply {
            this[0] = AirDropConstants.BLE_TYPE_AIRDROP
            this[1] = body.size.toByte()
            System.arraycopy(body, 0, this, 2, body.size)
        }
    }

    fun toHex(bytes: ByteArray): String =
        bytes.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
}
