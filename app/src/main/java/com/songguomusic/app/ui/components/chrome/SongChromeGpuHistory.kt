/*
 * Fresh scoped adaptation of Glass Island Android demo 1.4.0, Apache-2.0.
 * See LICENSE-APACHE-2.0.txt and NOTICE.txt here. Only SONG chrome consumes this core.
 */
package com.songguomusic.app.ui.components.chrome

import androidx.compose.runtime.State
import androidx.compose.runtime.staticCompositionLocalOf
import java.lang.ref.WeakReference

/** Real scroll/pager changes, independent of analysis completion or paint-only redraws. */
internal val LocalChromeSceneRevision = staticCompositionLocalOf<State<Long>?> { null }

/** Read-only Activity.dump evidence, without logging configuration or pixels. */
internal object ChromeRuntimeDiagnostics {
    private val fixedSources = mutableListOf<WeakReference<Any>>()

    @Synchronized fun attachFixedForeground(source: Any) {
        fixedSources.removeAll { it.get() == null }
        if (fixedSources.none { it.get() === source }) fixedSources += WeakReference(source)
    }

    @Synchronized fun detachFixedForeground(source: Any) {
        fixedSources.removeAll { it.get() == null || it.get() === source }
    }

    @Synchronized fun describe(): String {
        fixedSources.removeAll { it.get() == null }
        return "fixedForegroundSources=${fixedSources.size} liveBackdropOptics=true temporalAnalysis=false scene:none"
    }
}
