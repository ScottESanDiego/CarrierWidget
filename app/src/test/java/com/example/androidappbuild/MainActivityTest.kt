package com.example.androidappbuild

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [37], qualifiers = "en-rUS-w300dp-h800dp")
class MainActivityTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun randomCarrierAndMloSelectionSurviveActivityRecreation() {
        composeTestRule.onNodeWithText("Random").performScrollTo().performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodes(hasText("Random") and isSelected()).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Random").assertIsSelected()
        val selectedCarrier = previewCarrierName()

        composeTestRule.onNodeWithTag("simulate_mlo_switch").performScrollTo().performClick()
        composeTestRule.activityRule.scenario.recreate()

        composeTestRule.onNodeWithText("Random").assertIsSelected()
        composeTestRule.onNodeWithTag("simulate_mlo_switch").assertIsOn()
        assertEquals(selectedCarrier, previewCarrierName())
    }

    private fun previewCarrierName(): String =
        composeTestRule.onNodeWithTag("preview_carrier_name").fetchSemanticsNode()
            .config[SemanticsProperties.Text].single().text
}
