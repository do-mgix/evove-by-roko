package com.evove.app.screens

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.evove.app.Prefs
import com.evove.app.api.Api
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Starting an account over and deleting one, from the accounts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h851dp-xxhdpi")
class AccountsFlowTest {
    @get:Rule
    val rule = createComposeRule()
    private val calls = mutableListOf<String>()

    @Before
    fun setUp() {
        Prefs.init(ApplicationProvider.getApplicationContext())
        Prefs.accounts = emptyList()
        Prefs.remember("roko", "r1")
        Prefs.remember("tqzmkp", "t1", test = true, password = "segredo123")
        Prefs.use(Prefs.accounts.first())
        Api.fake = { method, path ->
            calls += "$method $path"
            """{"token":"t2","username":"tqzmkp","expires_at":"2026-11-22T08:30:12"}"""
        }
    }

    @Test
    fun startsATestAccountOverWithItsOwnPassword() {
        var reset: String? = null
        rule.setContent { AccountsScreen("tqzmkp", {}, {}, {}, {}, {}, onReset = { reset = it }) }
        rule.waitForIdle()
        rule.onNodeWithTag("manage").performClick()
        rule.onNodeWithText("TQZMKP").performClick()
        rule.onNodeWithText("REINICIAR PROGRESSO").performClick()
        rule.onAllNodesWithText("REINICIAR PROGRESSO")[0].performClick()
        rule.waitForIdle()
        assertEquals(listOf("POST /auth/me/reset"), calls)
        assertEquals("tqzmkp", reset)
        assertEquals("t2", Prefs.token)
        assertEquals("t2", Prefs.accounts.first { it.username == "tqzmkp" }.token)
    }

    @Test
    fun deletesAnAccountAndTakesItOff() {
        var gone: String? = null
        rule.setContent { AccountsScreen("tqzmkp", {}, {}, {}, {}, {}, onGone = { gone = it }) }
        rule.waitForIdle()
        rule.onNodeWithTag("manage").performClick()
        rule.onNodeWithText("TQZMKP").performClick()
        rule.onNodeWithText("APAGAR LOGIN").performClick()
        rule.onAllNodesWithText("APAGAR LOGIN")[0].performClick()
        rule.waitForIdle()
        assertEquals(listOf("DELETE /auth/me"), calls)
        assertEquals("tqzmkp", gone)
        assertEquals(listOf("roko"), Prefs.accounts.map { it.username })
    }

    @Test
    fun createsAndSwitchesInnerUsersWithoutChangingLogin() {
        Api.fake = { method, path ->
            calls += "$method $path"
            when {
                method == "POST" && path == "/profiles" ->
                    """{"profile":{"id":2,"name":"usuário 2","active":true,"actions":3,"attributes":0,"marks":0},
                        "items":[{"id":1,"name":"principal","active":false,"actions":43,"marks":269},{"id":2,"name":"usuário 2","active":true,"actions":3,"marks":0}]}"""
                path == "/profiles" ->
                    """{"login":"roko","logs":546,"items":[{"id":1,"name":"principal","active":true,"actions":43,"attributes":29,"marks":269}]}"""
                else -> "{}"
            }
        }
        rule.setContent { StartScreen("roko", {}, {}) }
        rule.waitForIdle()
        rule.onNodeWithTag("profiles").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("PRINCIPAL").assertExists()
        rule.onNodeWithTag("new-profile").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("create-profile-confirm").performClick()
        rule.waitForIdle()
        assert(calls.any { it == "POST /profiles" })
        rule.onNodeWithTag("profile-2").assertExists()
    }
}
