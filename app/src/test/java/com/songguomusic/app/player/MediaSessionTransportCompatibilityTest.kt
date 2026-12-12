package com.songguomusic.app.player

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class MediaSessionTransportCompatibilityTest {

    @Test
    fun `queue navigation commands cover all next and previous player commands`() {
        assertTrue(isMediaSessionQueueCommand(Player.COMMAND_SEEK_TO_NEXT))
        assertTrue(isMediaSessionQueueCommand(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
        assertTrue(isMediaSessionQueueCommand(Player.COMMAND_SEEK_TO_PREVIOUS))
        assertTrue(isMediaSessionQueueCommand(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))
        assertFalse(isMediaSessionQueueCommand(Player.COMMAND_PLAY_PAUSE))
    }

    @Test
    fun `single resolved online item still exposes next and previous when app queue is non-empty`() {
        assertTrue(mediaSessionHasQueueItem(queueSize = 1, playerHasItem = false))
        assertTrue(mediaSessionHasQueueItem(queueSize = 20, playerHasItem = false))
        assertTrue(mediaSessionHasQueueItem(queueSize = 0, playerHasItem = true))
        assertFalse(mediaSessionHasQueueItem(queueSize = 0, playerHasItem = false))
    }

    @Test
    fun `favorite button uses overflow slot and never conflicts with transport slots`() {
        assertEquals(CommandButton.SLOT_OVERFLOW, FAVORITE_MEDIA_BUTTON_SLOT)
        assertNotEquals(CommandButton.SLOT_BACK, FAVORITE_MEDIA_BUTTON_SLOT)
        assertNotEquals(CommandButton.SLOT_FORWARD, FAVORITE_MEDIA_BUTTON_SLOT)
        assertNotEquals(CommandButton.SLOT_CENTRAL, FAVORITE_MEDIA_BUTTON_SLOT)
    }

    @Test
    fun `notification actions always place previous play next before custom heart action`() {
        val raw = listOf("custom:heart", "transport:previous", "transport:play_pause", "transport:next")
        val ordered = orderMediaNotificationItems(raw) { it.startsWith("custom:") }
        assertEquals(
            listOf("transport:previous", "transport:play_pause", "transport:next", "custom:heart"),
            ordered,
        )
    }
}
