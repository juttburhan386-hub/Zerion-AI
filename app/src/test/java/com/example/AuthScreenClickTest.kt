package com.example

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.example.ui.screens.AuthScreen
import com.example.ui.theme.ZerionTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class AuthScreenClickTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun continueAsGuestTransitionsImmediately() {
        var guestClicked = false
        composeTestRule.setContent {
            var isGuest by remember { mutableStateOf(false) }
            ZerionTheme {
                if (isGuest) {
                    Text(
                        text = "Guest Chat Active",
                        modifier = Modifier.testTag("guest_chat_screen")
                    )
                } else {
                    AuthScreen(
                        onAuthSuccess = {},
                        onContinueAsGuest = {
                            guestClicked = true
                            isGuest = true
                        }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("continue_as_guest_button")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        composeTestRule.waitForIdle()

        assertTrue("Expected Continue as Guest click callback to fire", guestClicked)
        composeTestRule.onNodeWithTag("guest_chat_screen").assertIsDisplayed()
    }

    @Test
    fun googleSignInButtonIsVisibleAndClickable() {
        composeTestRule.setContent {
            ZerionTheme {
                AuthScreen(
                    onAuthSuccess = {},
                    onContinueAsGuest = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("google_sign_in_button")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("continue_as_guest_button")
            .assertIsDisplayed()
            .assertIsEnabled()
    }
}
