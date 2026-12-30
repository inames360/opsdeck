package com.opsdeck.app.ui

import com.opsdeck.app.ui.vpn.EditorTab
import com.opsdeck.app.ui.vpn.VpnProfileEditorState
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.XrayConfigBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the server editor saves, without the screen. */
class VpnProfileEditorStateTest {
    private val pin = "ab".repeat(32)
    private val link = "vless://11111111-2222-3333-4444-555555555555@edge.example.net:443?encryption=none&type=ws&security=tls&path=%2Fws" +
        "&alpn=h2&ech=example.org&vcn=cert.example.net&pcs=$pin&fromTheFuture=1#Edge"
    private val saved = VpnProfile(id = "a", name = "Edge", vlessUri = link, lastRealDelayMs = 80L, lastDelayCheckedAtMs = 5L)

    @Test
    fun `a new name keeps the link and the last test`() {
        val state = VpnProfileEditorState(saved)
        assertFalse(state.hasChanges(EditorTab.FIELDS, isLinkValid = true))
        state.name = "Tokyo"
        assertTrue(state.hasChanges(EditorTab.FIELDS, isLinkValid = true))
        assertEquals(saved.copy(name = "Tokyo"), state.toProfile(EditorTab.FIELDS))
    }

    @Test
    fun `a changed field keeps the settings that the editor does not show`() {
        val state = VpnProfileEditorState(saved)
        state.fields.path = "/other"
        val changed = state.toProfile(EditorTab.FIELDS)
        assertEquals(XrayConfigBuilder.parseProxyUri(link)?.copy(path = "/other"), XrayConfigBuilder.parseProxyUri(changed.vlessUri))
        assertEquals("it has to be tested again", 0L, changed.lastDelayCheckedAtMs)
    }

    @Test
    fun `the text of the link and the fields follow each other`() {
        val state = VpnProfileEditorState(null)
        state.fields.address = "edge.example.net"
        state.updateRawUri()
        assertEquals("half a server has no link", "", state.rawUri)
        state.applyParsedToFields(checkNotNull(XrayConfigBuilder.parseProxyUri(link)))
        assertEquals("Edge", state.name)
        assertEquals("/ws", state.fields.path)
        state.updateRawUri()
        assertEquals(state.uriOf(EditorTab.FIELDS), state.uriOf(EditorTab.LINK))
        assertTrue(pin in state.rawUri)
    }

    @Test
    fun `a link that cannot be read yet counts as a change`() {
        val state = VpnProfileEditorState(saved)
        state.rawUri = "vless://broken"
        assertTrue(state.hasChanges(EditorTab.LINK, isLinkValid = false))
    }
}
