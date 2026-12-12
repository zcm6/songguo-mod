package com.songguomusic.app.ui.screens.mine

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.plugins.InstalledMusicPlugin
import com.songguomusic.app.data.plugins.PluginManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceSwitcherRowsTest {
    @Test
    fun compactWithNoSessionsShowsOnlyLocal() {
        val rows = sourceSwitcherRows(listOf(builtin(MusicSource.QQ)), listOf(plugin("catalog")),
            pluginAccounts = emptyMap(), expanded = false)

        assertTrue(rows.items.isEmpty())
        assertSame(SourceSwitcherRow.Local, rows.pinnedLocal)
        assertFalse(rows.hasSignedIn("builtin:LOCAL"))
    }

    @Test
    fun localSurvivesBuiltinLoginAndLastLogout() {
        val signedOut = builtin(MusicSource.QQ)
        val signedIn = signedOut.copy(loggedIn = true, nickname = "松果", avatarUrl = "avatar")
        val compact = sourceSwitcherRows(listOf(signedIn), emptyList(), emptyMap(), expanded = false)
        val account = compact.items.single() as SourceSwitcherRow.SignedIn
        assertSame(SourceSwitcherRow.Local, compact.pinnedLocal)
        assertSame(signedIn, account.builtin)
        assertEquals(signedIn.nickname, account.nickname)
        assertEquals(signedIn.avatarUrl, account.avatarUrl)

        val expanded = sourceSwitcherRows(listOf(signedOut), emptyList(), emptyMap(), expanded = true)
        assertEquals(listOf("builtin:LOCAL", "source-separator", account.key), expanded.items.map { it.key })
        assertFalse(expanded.hasSignedIn(account.key))
        val folded = sourceSwitcherRows(listOf(signedOut), emptyList(), emptyMap(), expanded = false)
        assertTrue(folded.items.isEmpty())
        assertSame(SourceSwitcherRow.Local, folded.pinnedLocal)
    }

    @Test
    fun manyPluginAccountsLeaveLocalPinned() {
        val installed = (1..16).map { plugin("source-$it") }
        val sessions = installed.reversed().associate { it.manifest.id to SourceSwitcherPluginAccount(it.manifest.name, "") }
        val rows = sourceSwitcherRows(emptyList(), installed, sessions, expanded = false)

        assertEquals(installed.map { "plugin:${it.manifest.id}" }, rows.items.map { it.key })
        assertSame(SourceSwitcherRow.Local, rows.pinnedLocal)
        assertTrue(rows.hasSignedIn("plugin:source-16"))
        val signedOut = sourceSwitcherRows(emptyList(), installed, emptyMap(), expanded = false)
        assertTrue(signedOut.items.isEmpty())
        assertSame(SourceSwitcherRow.Local, signedOut.pinnedLocal)
    }

    @Test
    fun expandedKeepsOneLocalInExistingOrder() {
        val accounts = listOf(builtin(MusicSource.QISHUI), builtin(MusicSource.QQ, true),
            builtin(MusicSource.LOCAL), builtin(MusicSource.KUGOU), builtin(MusicSource.NETEASE, true))
        val plugins = listOf(plugin("pending"), plugin("z"), plugin("disabled", enabled = false), plugin("a"))
        val sessions = listOf("a", "disabled", "z").associateWith { SourceSwitcherPluginAccount(it, "") }
        val rows = sourceSwitcherRows(accounts, plugins, sessions, expanded = true)

        assertEquals(listOf("builtin:QQ", "builtin:NETEASE", "plugin:z", "plugin:a", "builtin:LOCAL",
            "source-separator", "builtin:QISHUI", "builtin:KUGOU", "plugin:pending"), rows.items.map { it.key })
        assertNull(rows.pinnedLocal)
        val compact = sourceSwitcherRows(accounts, plugins, sessions, expanded = false)
        assertEquals(rows.items.takeWhile { it != SourceSwitcherRow.Local }, compact.items)
        assertSame(SourceSwitcherRow.Local, compact.pinnedLocal)
    }

    private fun builtin(source: MusicSource, loggedIn: Boolean = false) = MusicAccountUiModel(
        source = source, loggedIn = loggedIn, nickname = "", avatarUrl = "", isVip = false,
        writeReady = false, playlistCount = 0, loading = false, statusMessage = "",
    )

    private fun plugin(id: String, enabled: Boolean = true) = InstalledMusicPlugin(
        manifest = PluginManifest(id = id, name = id, version = "1"), enabled = enabled,
    )
}
