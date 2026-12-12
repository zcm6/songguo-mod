package com.songguomusic.app.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import okio.FileSystem
import okio.Path.Companion.toOkioPath

internal suspend fun withPreferenceStore(file: File, block: suspend (DataStore<Preferences>) -> Unit) {
    val job = SupervisorJob()
    try {
        // JVM Android stubs report SDK_INT 0, so FileStorage uses renameTo, which
        // cannot replace an existing file on Windows. Okio uses the JVM's NIO move.
        val store = PreferenceDataStoreFactory.create(
            storage = OkioStorage(FileSystem.SYSTEM, PreferencesSerializer) { file.toOkioPath() },
            scope = CoroutineScope(Dispatchers.IO + job),
        )
        block(store)
    } finally {
        job.cancelAndJoin()
    }
}
