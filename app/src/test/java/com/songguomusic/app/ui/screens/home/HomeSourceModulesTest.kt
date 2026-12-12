package com.songguomusic.app.ui.screens.home

import com.songguomusic.app.data.prefs.HomeModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HomeSourceModulesTest {
    @Test
    fun localHomeOffersOnlyListeningImmersiveAndRecentCards() {
        val local = HomeBrowsingSource("builtin:LOCAL")
        assertEquals(
            setOf(HomeModule.WEEKLY_LISTENING, HomeModule.LISTENING_CURVE, HomeModule.IMMERSIVE, HomeModule.RECENT_PLAYBACK),
            local.configurableHomeModules().toSet(),
        )
        assertNull(local.homeRecommendationMessage(hasRecommendations = false, pluginUnavailable = false))
        assertNull(local.homeRecommendationMessage(hasRecommendations = true, pluginUnavailable = true))
    }

    @Test
    fun localTrayFiltersStoredCardsAndOnlineSelectionRestoresTheSameChoices() {
        val savedOrder = listOf(HomeModule.IMMERSIVE, HomeModule.NETEASE_RADAR, HomeModule.WEEKLY_LISTENING)
        val local = HomeBrowsingSource("builtin:LOCAL").configurableHomeModules()
        assertEquals(listOf(HomeModule.IMMERSIVE, HomeModule.WEEKLY_LISTENING), savedOrder.filter(local::contains))
        assertEquals(setOf(HomeModule.RECENT_PLAYBACK, HomeModule.LISTENING_CURVE), (local - savedOrder.toSet()).toSet())

        val online = HomeBrowsingSource("builtin:NETEASE").configurableHomeModules()
        assertEquals(savedOrder, savedOrder.filter(online::contains))
        assertEquals(HomeModule.entries.filterNot(savedOrder::contains), online.filterNot(savedOrder::contains))
    }

    @Test
    fun qishuiSupportsHomeRecommendationsAndLoginPrompt() {
        val qishui = HomeBrowsingSource("builtin:QISHUI")
        assertEquals(HomeModule.entries, qishui.configurableHomeModules())
        assertEquals("登录音乐账号后，这里会显示对应音源的每日推荐",
            qishui.homeRecommendationMessage(hasRecommendations = false, pluginUnavailable = false))
        assertNull(qishui.homeRecommendationMessage(hasRecommendations = true, pluginUnavailable = false))
        assertEquals(HomeModule.entries, HomeBrowsingSource("builtin:QQ").configurableHomeModules())
    }

    @Test
    fun restoringASelectionSuppressesRecommendationsUntilTheSourceIsKnown() {
        val pending: HomeBrowsingSource? = null
        assertEquals(HomeBrowsingSource("builtin:LOCAL").configurableHomeModules(), pending.configurableHomeModules())
        assertNull(pending.homeRecommendationMessage(hasRecommendations = false, pluginUnavailable = false))

        val allSources = HomeBrowsingSource(null)
        assertEquals(HomeModule.entries, allSources.configurableHomeModules())
        assertNotNull(allSources.homeRecommendationMessage(hasRecommendations = false, pluginUnavailable = false))
        assertNull(allSources.homeRecommendationMessage(hasRecommendations = true, pluginUnavailable = false))
    }
}
