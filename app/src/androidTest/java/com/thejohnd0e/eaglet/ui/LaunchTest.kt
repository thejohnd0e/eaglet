package com.thejohnd0e.eaglet.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.thejohnd0e.eaglet.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class LaunchTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun firstRun() {
        compose.onNodeWithText("Connect to Eagle").assertIsDisplayed()
    }

    /** Material's own labels for TalkBack must also be English on any device. */
    @Test
    fun systemLabelsAreEnglish() {
        assertEquals("en", compose.activity.resources.configuration.locales[0].language)
    }
}
