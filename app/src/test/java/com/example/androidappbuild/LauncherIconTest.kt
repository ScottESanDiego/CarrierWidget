package com.example.androidappbuild

import android.content.Context
import android.graphics.drawable.AdaptiveIconDrawable
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [37])
class LauncherIconTest {

    @Test
    fun adaptiveLauncherIcon_hasBackgroundForegroundAndMonochrome() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(R.mipmap.ic_launcher, context.applicationInfo.icon)

        val launcherDrawable = ContextCompat.getDrawable(context, R.mipmap.ic_launcher)
        assertTrue(launcherDrawable is AdaptiveIconDrawable)
        val adaptiveIcon = launcherDrawable as AdaptiveIconDrawable
        assertNotNull(adaptiveIcon.background)
        assertNotNull(adaptiveIcon.foreground)
        assertNotNull(adaptiveIcon.monochrome)
    }

    @Test
    fun roundLauncherIcon_isAdaptiveIcon() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val roundDrawable = ContextCompat.getDrawable(context, R.mipmap.ic_launcher_round)
        assertTrue(roundDrawable is AdaptiveIconDrawable)
    }
}
