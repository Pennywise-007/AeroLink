package com.aerolink.awdl

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalBackendContractTest {
    @Test
    fun identifiesOnlyGenuineAwdlInterfaceNames() {
        assertTrue(ExternalBackendContract.isAwdlInterfaceName("awdl0"))
        assertTrue(ExternalBackendContract.isAwdlInterfaceName("mosey0"))
        assertTrue(ExternalBackendContract.isAwdlInterfaceName("wonder0"))
        assertFalse(ExternalBackendContract.isAwdlInterfaceName("wlan0"))
        assertFalse(ExternalBackendContract.isAwdlInterfaceName("p2p0"))
        assertFalse(ExternalBackendContract.isAwdlInterfaceName("lo"))
        assertFalse(ExternalBackendContract.isAwdlInterfaceName("rmnet_data0"))
    }
}
