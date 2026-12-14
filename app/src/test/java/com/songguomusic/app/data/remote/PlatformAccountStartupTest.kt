package com.songguomusic.app.data.remote

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformAccountStartupTest {
    @Test fun restoredSessionDependenciesExistBeforeTheFirstStartupCollector() {
        // Kotlin runs property initializers and init blocks in source order. Check that
        // invariant directly instead of trying to win an IO race against a real DataStore.
        val path = "src/main/java/com/songguomusic/app/data/remote/PlatformAccountRepository.kt"
        val source = File(path).takeIf { it.isFile } ?: File("app", path)
        val repository = source.readText().substringAfter("class PlatformAccountRepository ", "")
        val firstLaunch = repository.indexOf("verificationScope.launch")
        assertTrue("Expected the account startup collector", firstLaunch >= 0)
        for (dependency in listOf("crypto", "parsedAccounts", "decryptedCookieCache")) {
            val initializer = repository.indexOf("private val $dependency =")
            assertTrue("$dependency must be initialized before the startup collector can run",
                initializer in 0 until firstLaunch)
        }
    }
}
