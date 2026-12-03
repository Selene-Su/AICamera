package com.example.ai_camera.cloud

import java.net.ConnectException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudBackendSettingsTest {
    @Test fun acceptsHttpsGatewayPrefixAndUsbLoopback() {
        assertEquals("https://host.example/camera", CloudBackendSettings.normalize(" https://host.example/camera/ "))
        assertEquals("http://127.0.0.1:8787", CloudBackendSettings.normalize("http://127.0.0.1:8787/"))
        assertEquals("", CloudBackendSettings.normalize("  "))
    }

    @Test fun rejectsRemoteCleartextAndCredentialsInAddress() {
        for (address in listOf("http://host.example", "http://localhost.example:8787", "ftp://localhost",
            "https://user:secret@host.example", "https://host.example?token=x", "https://host.example#state",
            "https://host.example:65536")) {
            assertThrows(IllegalArgumentException::class.java) { CloudBackendSettings.normalize(address) }
        }
    }

    @Test fun loopbackConnectionFailureExplainsUsbDependency() {
        assertTrue(CloudBackendSettings.failureMessage(ConnectException(), "http://127.0.0.1:8787", "构图").contains("USB"))
        assertTrue(CloudBackendSettings.failureMessage(ConnectException(), "https://camera.example", "构图").contains("服务状态"))
    }
}
