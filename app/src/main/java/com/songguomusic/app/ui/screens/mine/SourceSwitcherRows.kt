package com.songguomusic.app.ui.screens.mine

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.plugins.InstalledMusicPlugin

internal sealed interface SourceSwitcherRow {
    val key: String

    data object Local : SourceSwitcherRow {
        override val key = "builtin:LOCAL"
    }

    data class SignedIn(
        override val key: String,
        val sourceName: String,
        val nickname: String,
        val avatarUrl: String,
        val builtin: MusicAccountUiModel? = null,
        val plugin: InstalledMusicPlugin? = null,
    ) : SourceSwitcherRow

    data class SignedOutBuiltin(val account: MusicAccountUiModel) : SourceSwitcherRow {
        override val key = "builtin:${account.source.name}"
    }

    data class OtherPlugin(val plugin: InstalledMusicPlugin) : SourceSwitcherRow {
        override val key = "plugin:${plugin.manifest.id}"
    }

    data object Divider : SourceSwitcherRow {
        override val key = "source-separator"
    }
}

internal data class SourceSwitcherRows(
    val items: List<SourceSwitcherRow>,
    val pinnedLocal: SourceSwitcherRow.Local?,
) {
    fun hasSignedIn(key: String?): Boolean =
        key != null && items.any { it is SourceSwitcherRow.SignedIn && it.key == key }
}

internal fun sourceSwitcherRows(
    accounts: List<MusicAccountUiModel>,
    plugins: List<InstalledMusicPlugin>,
    pluginAccounts: Map<String, SourceSwitcherPluginAccount>,
    expanded: Boolean,
): SourceSwitcherRows {
    val (signedIn, signedOut) = accounts.filterNot { it.source == MusicSource.LOCAL }.partition { it.loggedIn }
    val (signedInPlugins, otherPlugins) = plugins.filter { it.enabled }.partition { it.manifest.id in pluginAccounts }
    val items = buildList {
        for (account in signedIn) {
            val name = account.source.displayName
            add(SourceSwitcherRow.SignedIn("builtin:${account.source.name}", name,
                account.nickname.ifBlank { name }, account.avatarUrl, builtin = account))
        }
        for (plugin in signedInPlugins) {
            val account = pluginAccounts.getValue(plugin.manifest.id)
            val name = plugin.manifest.name
            add(SourceSwitcherRow.SignedIn("plugin:${plugin.manifest.id}", name,
                account.nickname.ifBlank { name }, account.avatarUrl, plugin = plugin))
        }
        if (expanded) {
            add(SourceSwitcherRow.Local)
            if (signedOut.isNotEmpty() || otherPlugins.isNotEmpty()) add(SourceSwitcherRow.Divider)
            signedOut.forEach { add(SourceSwitcherRow.SignedOutBuiltin(it)) }
            otherPlugins.forEach { add(SourceSwitcherRow.OtherPlugin(it)) }
        }
    }
    return SourceSwitcherRows(items, pinnedLocal = SourceSwitcherRow.Local.takeUnless { expanded })
}
