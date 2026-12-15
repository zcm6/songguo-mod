package com.songguomusic.app.data.remote

import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.UUID
import javax.crypto.SecretKeyFactory
import org.junit.Assert.*
import org.junit.Test

class QishuiAndroidKeystoreTest {
    @Test fun dedicatedKeysAreNonExportableAndSurviveReload() {
        // Never read or delete a user's production key, including during a failed run.
        val alias = "${QISHUI_PLAYBACK_KEY_ALIAS}_test_${UUID.randomUUID()}"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        try {
            val key = AndroidSessionKey(alias).getOrCreateKey()
            assertNull(key.encoded)
            val info = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore")
                .getKeySpec(key, KeyInfo::class.java) as KeyInfo
            assertEquals(256, info.keySize)
            assertTrue(KeyProperties.BLOCK_MODE_GCM in info.blockModes)
            val ciphertext = AccountSessionCipher { key }.encrypt("sessionid=fixture")
            assertEquals("sessionid=fixture", AccountSessionCipher(AndroidSessionKey(alias)::getOrCreateKey).decrypt(ciphertext))
        } finally {
            store.deleteEntry(alias)
        }
    }
}
