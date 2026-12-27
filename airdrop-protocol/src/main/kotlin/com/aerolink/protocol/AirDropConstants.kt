package com.aerolink.protocol

/**
 * Standard AirDrop wire constants informed by public protocol research
 * and MIT-licensed AirDrop-for-Everything / qualcomm-airdrop references.
 */
object AirDropConstants {
    const val AIRDROP_PORT: Int = 8771
    const val AIRDROP_LEGACY_PORT: Int = 8770
    const val SERVICE_TYPE: String = "_airdrop._tcp.local."
    const val LOCAL_DOMAIN: String = "local."

    // TXT record `flags` capability bitmask.
    const val SUPPORTS_URL: Int = 0x01
    const val SUPPORTS_DVZIP: Int = 0x02
    const val SUPPORTS_PIPELINING: Int = 0x04
    const val SUPPORTS_MIXED_TYPES: Int = 0x08
    const val SUPPORTS_IRIS: Int = 0x40
    const val SUPPORTS_DISCOVER_MAYBE: Int = 0x80
    const val SUPPORTS_ASSET_BUNDLE: Int = 0x200

    /** Default advertised capability flags: URL | MIXED_TYPES | DISCOVER (0x89 = 137). */
    const val FLAGS_DEFAULT: Int =
        SUPPORTS_DISCOVER_MAYBE or SUPPORTS_MIXED_TYPES or SUPPORTS_URL

    const val DEVICE_SUPPORT_FLAGS: Long = 0x7FFL
    const val UPLOAD_CONTENT_TYPE: String = "application/x-dvzip"
    const val MEDIA_CAPABILITIES_JSON: String = "{\"Version\": 1}"

    // Apple BLE Continuity AirDrop wake advertisement constants.
    const val APPLE_COMPANY_ID: Int = 0x004C
    const val BLE_TYPE_AIRDROP: Byte = 0x05
    const val BLE_AIRDROP_BODY_LENGTH: Int = 18

    // AWDL vendor OUI (informational for diagnostics & future backends).
    val AWDL_VENDOR_OUI: ByteArray = byteArrayOf(0x00, 0x17, 0xF2.toByte())

    // Receiver safety bounds.
    const val MAX_METADATA_BYTES: Long = 1024L * 1024L // 1 MiB for /Discover and /Ask
    const val MAX_ARCHIVE_MEMBERS: Int = 512
    const val DEFAULT_MAX_TRANSFER_BYTES: Long = 2L * 1024L * 1024L * 1024L // 2 GiB
    const val MIN_FREE_SPACE_BYTES: Long = 1024L * 1024L * 1024L // keep >= 1 GiB free
    const val DEFAULT_MAX_RECEIVE_PERCENT: Int = 30
    const val MAX_CONCURRENT_UPLOADS: Int = 2
    const val CONSENT_TIMEOUT_MS: Long = 60_000L
    const val SOCKET_IDLE_TIMEOUT_MS: Int = 30_000

    /** Default model identifier presented during /Discover and /Ask negotiation. */
    const val DEFAULT_MODEL_NAME: String = "AeroLink1,1"

    fun utiForExtension(filename: String): String {
        val ext = filename.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "jpg", "jpeg" -> "public.jpeg"
            "png" -> "public.png"
            "gif" -> "public.gif"
            "heic" -> "public.heic"
            "webp" -> "org.webmproject.webp"
            "mp4", "mov", "m4v" -> "public.movie"
            "mp3", "m4a", "aac" -> "public.audio"
            "wav" -> "com.microsoft.waveform-audio"
            "pdf" -> "com.adobe.pdf"
            "txt", "md", "log" -> "public.plain-text"
            "html", "htm" -> "public.html"
            "zip" -> "public.zip-archive"
            "json" -> "public.json"
            "csv" -> "public.comma-separated-values-text"
            else -> "public.data"
        }
    }
}

class AirDropProtocolException(message: String, cause: Throwable? = null) :
    Exception(message, cause)
