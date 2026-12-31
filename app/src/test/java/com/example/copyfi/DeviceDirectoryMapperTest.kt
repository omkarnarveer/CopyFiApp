package com.example.copyfi

import com.example.copyfi.model.LanDevice
import com.example.copyfi.model.PairedSession
import com.example.copyfi.ui.state.DeviceDirectoryMapper
import com.example.copyfi.ui.state.DeviceItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceDirectoryMapperTest {
    @Test
    fun pairedSessionMergesWithMatchingLanDeviceWithoutDuplication() {
        val session = PairedSession(
            session_id = "sess-1",
            peer_id = "pc-uuid-1",
            peer_name = "Workstation-PC",
            peer_host = "192.168.1.25",
            peer_port = 38526,
            sas_code = "123-456",
            roles = listOf("receive", "browse", "send"),
            encrypted = true,
        )
        val offlineSaved = PairedSession(
            session_id = "sess-2",
            peer_id = "laptop-uuid-2",
            peer_name = "Laptop-Offline",
            peer_host = "192.168.1.99",
            peer_port = 38526,
            sas_code = "654-321",
        )
        val lan = listOf(
            LanDevice(
                ip = "192.168.1.25",
                name = "Workstation-PC",
                device_hint = "Windows 11",
                is_copyfi = true,
                paired = true,
                device_id = "pc-uuid-1",
                share_port = 38526,
                os = "Windows",
                session_id = "sess-1",
                sas_code = "123-456",
            ),
            LanDevice(
                ip = "192.168.1.40",
                name = "Phone-B",
                device_hint = "Android",
                is_copyfi = true,
                paired = false,
                device_id = "android-2",
                share_port = 38526,
                os = "Android",
            ),
            LanDevice(
                ip = "192.168.1.50",
                name = "Chrome Browser",
                device_hint = "Web Drop",
                is_webdrop = true,
                client_id = "wc-1",
            ),
        )

        val unified = DeviceDirectoryMapper.buildUnifiedList(
            pairedSessions = listOf(session, offlineSaved),
            activeSessionId = "sess-1",
            lanDevices = lan,
        )

        // Expect 4 items: 2 paired (1 merged online, 1 offline), 1 unpaired LAN, 1 web browser
        assertEquals(4, unified.size)
        val pairedFirst = unified[0] as DeviceItem.PairedLanPeer
        assertTrue(pairedFirst.isActive)
        assertTrue(pairedFirst.isOnline)
        assertEquals("Connected", pairedFirst.badgeText)

        val pairedSecond = unified[1] as DeviceItem.PairedLanPeer
        assertEquals("Saved", pairedSecond.badgeText)
        assertEquals(1, unified.count { it is DeviceItem.DiscoveredLanPeer })
        assertEquals(1, unified.count { it is DeviceItem.WebBrowserPeer })
    }
}
