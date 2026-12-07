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
        for (address in listOf("http://host.example", "http://10.0.2.2:8787", "http://localhost.example:8787", "ftp://localhost",
            "https://user:secret@host.example", "https://host.example?token=x", "https://host.example#state",
            "https://host.example:65536")) {
            assertThrows(IllegalArgumentException::class.java) { CloudBackendSettings.normalize(address) }
        }
    }

    @Test fun loopbackConnectionFailureExplainsUsbDependency() {
        assertTrue(CloudBackendSettings.failureMessage(ConnectException(), "http://127.0.0.1:8787", "构图").contains("USB"))
        assertTrue(CloudBackendSettings.failureMessage(ConnectException(), "https://camera.example", "构图").contains("服务状态"))
    }

    @Test fun teamSessionExpiryAndDisabledInferenceHaveDifferentRemedies() {
        val url = "https://camera.example"
        assertTrue(CloudBackendSettings.failureMessage(CloudHttpException(401, "AUTH_REQUIRED"), url, "构图")
            .contains("登录"))
        assertTrue(CloudBackendSettings.failureMessage(CloudHttpException(403, "CLOUD_DISABLED"), url, "构图")
            .contains("本机拍照"))
        assertEquals("团队模型服务尚未就绪", CloudBackendSettings.failureMessage(
            CloudHttpException(503, "CLOUD_UNAVAILABLE", "团队模型服务尚未就绪"), url, "构图"))
    }
}
