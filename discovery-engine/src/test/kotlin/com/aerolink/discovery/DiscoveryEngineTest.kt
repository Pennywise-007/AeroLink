package com.aerolink.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet6Address

class DiscoveryEngineTest {
    @Test
    fun blePayloadShapesAreExactLengthAndHeader() {
        val v1 = BleAdvertPayload.build(BleAdvertArm.LEGACY_V1)
        assertEquals(20, v1.size)
        assertEquals(0x05.toByte(), v1[0])
        assertEquals(0x12.toByte(), v1[1])
        assertEquals(0x01.toByte(), v1[10])

        val v2 = BleAdvertPayload.build(BleAdvertArm.V2)
        assertEquals(20, v2.size)
        assertEquals(0x02.toByte(), v2[10])

        val os26 = BleAdvertPayload.build(
            arm = BleAdvertArm.OS26,
            authTag = byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte()),
        )
        assertEquals(20, os26.size)
        assertEquals(0x40.toByte(), os26[2])
        assertEquals(0xAA.toByte(), os26[3])
        assertEquals(0x03.toByte(), os26[10])
    }

    @Test
    fun mdnsAnnouncementContainsAirDropServiceAndFlags() {
        val addr = Inet6Address.getByName("fe80::1234:5678:9abc:def0") as Inet6Address
        val pkt = AirDropMdnsResponder.buildAnnouncementPacket(
            serviceInstance = "aabbccddeeff._airdrop._tcp.local.",
            hostFqdn = "aerolink.local.",
            port = 8771,
            flags = 137,
            address = addr,
        )
        val text = String(pkt, Charsets.ISO_8859_1)
        assertTrue(text.contains("_airdrop"))
        assertTrue(text.contains("flags=137"))
        assertTrue(text.contains("aerolink"))
    }
}
