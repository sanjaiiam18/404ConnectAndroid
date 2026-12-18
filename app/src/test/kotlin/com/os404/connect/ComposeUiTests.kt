package com.os404.connect

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.os404.connect.continuity.CallsSmsStatusHelper
import com.os404.connect.core.common.components.GlassCard
import com.os404.connect.core.common.components.StatusPill
import com.os404.connect.core.common.components.VerificationCodeBox
import com.os404.connect.core.common.model.ConnectionState
import com.os404.connect.core.common.theme.ConnectTheme
import com.os404.connect.core.common.theme.ThemeMode
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComposeUiTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `status pill and verification code box render accurately in dark theme`() {
        composeRule.setContent {
            ConnectTheme(themeMode = ThemeMode.DARK) {
                GlassCard(highlighted = true) {
                    StatusPill(state = ConnectionState.CONNECTED)
                    VerificationCodeBox(code = "404721")
                }
            }
        }

        composeRule.onNodeWithText("CONNECTED").assertIsDisplayed()
        composeRule.onNodeWithText("VERIFICATION CODE").assertIsDisplayed()
        composeRule.onNodeWithText("404  721").assertIsDisplayed()
    }

    @Test
    fun `status pill and verification code box render accurately in light theme`() {
        composeRule.setContent {
            ConnectTheme(themeMode = ThemeMode.LIGHT) {
                GlassCard(highlighted = false) {
                    StatusPill(state = ConnectionState.RECONNECTING)
                    VerificationCodeBox(code = "123456")
                }
            }
        }

        composeRule.onNodeWithText("RECONNECTING").assertIsDisplayed()
        composeRule.onNodeWithText("123  456").assertIsDisplayed()
    }

    @Test
    fun `calls sms role inspector reports false by default without bypassing roles`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val status = CallsSmsStatusHelper.inspect(ctx, notificationListenerGranted = false)
        assertFalse(status.dialerRoleHeld)
        assertFalse(status.smsRoleHeld)
        assertFalse(status.notificationListenerGranted)
    }
}
