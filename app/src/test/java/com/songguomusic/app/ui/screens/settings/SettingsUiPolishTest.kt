package com.songguomusic.app.ui.screens.settings

import androidx.compose.ui.geometry.Rect
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.songguomusic.app.R
import com.songguomusic.app.data.prefs.DEFAULT_NEIGHBOR_PREFETCH_COUNT
import com.songguomusic.app.data.prefs.DisplayRefreshRatePreference
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.lyrics.computeLyricsSettingsFluidPose
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.computeSettingsSwitchThumbPose
import com.songguomusic.app.ui.components.rubberBandSwitchDrag
import com.songguomusic.app.ui.components.softLiquidDrawableFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SettingsUiPolishTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun defaultNeighborPrefetchIsOneTrack() = runBlocking {
        assertEquals(1, DEFAULT_NEIGHBOR_PREFETCH_COUNT)
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
            File(folder.root, "neighbor_default.preferences_pb")
        }
        try {
            val settings = SettingsRepository(store)
            assertEquals(1, settings.neighborPrefetchCount.first())
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun displayRefreshRateLabelsAndListeningCategoryTitleMatchSpec() {
        assertEquals(listOf("动态", "全高", "节能"), DisplayRefreshRatePreference.entries.map { it.label })
        assertEquals("动态", DisplayRefreshRatePreference.FOLLOW_DISPLAY.label)
        assertEquals("全高", DisplayRefreshRatePreference.LOCKED_HIGH.label)
        assertEquals("节能", DisplayRefreshRatePreference.POWER_SAVING_60.label)
        assertEquals("聆听藏馆", SettingsCategory.LISTENING.title)
        assertEquals(R.drawable.soft_liquid_backup_export, softLiquidDrawableFor(SoftLiquidGlyph.BACKUP_EXPORT))
        assertEquals(R.drawable.soft_liquid_backup_import, softLiquidDrawableFor(SoftLiquidGlyph.BACKUP_IMPORT))
        assertEquals(R.drawable.soft_liquid_wallpaper, softLiquidDrawableFor(SoftLiquidGlyph.WALLPAPER))
    }

    @Test
    fun backupPasswordCardFlowsContinuouslyFromTopRightIconOrigin() {
        val source = Rect(left = 1136f, top = 510f, right = 1312f, bottom = 686f)
        val target = Rect(left = 48f, top = 510f, right = 1392f, bottom = 1190f)
        val start = computeLyricsSettingsFluidPose(source, target, 0f, 0f, 0f, 0f, closing = false, previewExit = 0f, density = 4f)
        assertEquals(source, start.glassPose.bounds)
        assertEquals(0f, start.glassPose.shellAlpha, 1e-4f)
        assertEquals(1f, start.glyphAlpha, 1e-4f)

        val mid = computeLyricsSettingsFluidPose(source, target, 0.35f, 0.30f, 2.2f, 1.9f, closing = false, previewExit = 0f, density = 4f)
        assertTrue("mid-flight backup card must attach a live GPU SDF liquid neck", mid.glassPose.accountFusion != null)
        assertEquals("top edge stays anchored to backup icon Y during downward pour", source.top, mid.glassPose.bounds.top, 1f)
        assertTrue("mid-flight shell stays 100% solid", mid.glassPose.shellAlpha > 0.99f)

        val settled = computeLyricsSettingsFluidPose(source, target, 1f, 1f, 0f, 0f, closing = false, previewExit = 0f, density = 4f)
        assertEquals(target, settled.glassPose.bounds)
        assertEquals(1f, settled.glassPose.contentAlpha, 1e-4f)
        assertEquals(0f, settled.glyphAlpha, 1e-4f)
    }

    @Test
    fun liquidGlassSwitchPoseIsIdleAtRestAndElasticDuringInteraction() {
        val rest = computeSettingsSwitchThumbPose(
            position = 1f,
            velocity = 0f,
            pressProgress = 0f,
            spatialMotionEnabled = true,
            enabled = true,
        )
        assertEquals(1f, rest.clampedProgress, 1e-4f)
        assertEquals(0f, rest.lensLift, 1e-4f)
        assertEquals(1f, rest.thumbScaleX, 1e-4f)
        assertEquals(1f, rest.thumbScaleY, 1e-4f)
        assertEquals(1f, rest.trackScaleX, 1e-4f)

        val pressed = computeSettingsSwitchThumbPose(
            position = 0f,
            velocity = 0f,
            pressProgress = 1f,
            spatialMotionEnabled = true,
            enabled = true,
        )
        assertEquals(1f, pressed.lensLift, 1e-4f)
        assertTrue("pressed thumb should inflate horizontally", pressed.thumbScaleX > 1.12f)
        assertTrue("pressed thumb should inflate vertically", pressed.thumbScaleY > 1.08f)
        assertTrue("pressed track should breathe subtly", pressed.trackScaleX > 1.01f)

        val fastGlide = computeSettingsSwitchThumbPose(
            position = 0.55f,
            velocity = 8.5f,
            pressProgress = 0f,
            spatialMotionEnabled = true,
            enabled = true,
        )
        assertTrue("fast glide should activate liquid lens", fastGlide.lensLift > 0.8f)
        assertTrue("fast glide should stretch thumb horizontally", fastGlide.thumbScaleX > 1.10f)
        assertTrue("fast glide should conserve volume by compressing Y", fastGlide.thumbScaleY < 0.96f)

        val overshoot = computeSettingsSwitchThumbPose(
            position = 1.08f,
            velocity = 1.2f,
            pressProgress = 0f,
            spatialMotionEnabled = true,
            enabled = true,
        )
        assertEquals(1f, overshoot.clampedProgress, 1e-4f)
        assertEquals(1.08f, overshoot.centerFraction, 1e-4f)

        val reduced = computeSettingsSwitchThumbPose(
            position = 1.08f,
            velocity = 8f,
            pressProgress = 1f,
            spatialMotionEnabled = false,
            enabled = true,
        )
        assertEquals(0f, reduced.lensLift, 1e-4f)
        assertEquals(1f, reduced.thumbScaleX, 1e-4f)
        assertEquals(1f, reduced.thumbScaleY, 1e-4f)
        assertEquals(1f, reduced.centerFraction, 1e-4f)
    }

    @Test
    fun switchDragRubberBandRemainsSmoothAndBounded() {
        assertEquals(0f, rubberBandSwitchDrag(0f), 1e-5f)
        assertEquals(0.45f, rubberBandSwitchDrag(0.45f), 1e-5f)
        assertEquals(1f, rubberBandSwitchDrag(1f), 1e-5f)
        val leftOver = rubberBandSwitchDrag(-0.4f)
        val rightOver = rubberBandSwitchDrag(1.4f)
        assertTrue("left over-drag should be slightly negative and bounded", leftOver < 0f && leftOver > -0.14f)
        assertTrue("right over-drag should exceed 1 and stay bounded", rightOver > 1f && rightOver < 1.14f)
    }
}
