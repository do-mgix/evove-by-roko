package com.evove.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.evove.app.Prefs
import com.evove.app.api.Api
import com.evove.app.ui.Frame
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The day's schedule in the plan, the records' times and marks, and the
 *  journal read apart, against answers the server gave. With -Pshots it also
 *  leaves pictures of the panes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h851dp-xxhdpi")
class ScheduleFlowTest {
    @get:Rule
    val rule = createComposeRule()
    private val calls = mutableListOf<String>()

    @Before
    fun setUp() {
        Prefs.init(ApplicationProvider.getApplicationContext())
        Api.fake = { method, path ->
            calls += "$method $path"
            when {
                path.startsWith("/agenda/day") -> DAY
                path == "/agenda/today" -> TODAY
                path == "/agenda" -> WEEK
                path.startsWith("/journal") -> JOURNAL
                path == "/actions" -> ACTIONS
                else -> "{}"
            }
        }
    }

    private fun shot(name: String) {
        val dir = System.getProperty("evove.shots") ?: return
        rule.onRoot().captureRoboImage("$dir/$name.png")
    }

    private fun open() {
        rule.mainClock.autoAdvance = false
        rule.setContent { Box(Modifier.fillMaxSize().background(Color.Black).padding(8.dp)) { Frame { AgendaScreen({}, {}, {}) } } }
        rule.mainClock.advanceTimeBy(2000)
    }

    private fun plan() {
        open()
        rule.onNodeWithTag("plan").performClick()
        rule.mainClock.advanceTimeBy(1000)
    }

    @Test
    fun recordsShowTheirTimeInsteadOfAPeriod() {
        open()
        rule.onNodeWithText("08:13").assertExists()
        rule.onNodeWithText("21:40").assertExists()
        shot("agenda-records-times")
    }

    @Test
    fun listsTodaysSlotsInThePlan() {
        plan()
        assertTrue(calls.toString(), calls.any { it == "GET /agenda/today" })
        assertEquals(3, rule.onAllNodesWithTag("slot").fetchSemanticsNodes().size)
        rule.onNodeWithText("agora").assertExists()
        rule.onNodeWithText("11:00–17:20").assertExists()
        shot("agenda-plan-slots")
    }

    @Test
    fun opensANewSlot() {
        plan()
        rule.onNodeWithText("HORÁRIO").performClick()
        rule.mainClock.advanceTimeBy(1000)
        rule.onNodeWithText("TRABALHO").performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("dias · nenhum é todo dia", ignoreCase = true).assertExists()
        rule.onNodeWithText("QUA").performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithTag("slot-start").assertExists()
        shot("agenda-new-slot")
    }

    @Test
    fun readsTheJournalApart() {
        open()
        rule.onNodeWithTag("journal").performClick()
        rule.mainClock.advanceTimeBy(1000)
        rule.onNodeWithText(" trabalho [6–8 h] - escrita", substring = true).assertExists()
        shot("agenda-journal-thoughts")
        rule.onNodeWithTag("journal-logs").performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText(" 2140 jogos [1–2h]", substring = true).assertExists()
        shot("agenda-journal-logs")
    }

    private companion object {
        val DAY = """{"date":"2026-10-28","offset":0,"day":45,"logs":[
            {"id":1,"timestamp":"28 10 2026 : 08:13:02","content":"TRABALHO [6–8 h]","tokens":2,"agenda_item":"ag_1","on_time":true,"thought":{"id":9,"content":"escrita"}},
            {"id":2,"timestamp":"28 10 2026 : 21:40:11","content":"JOGOS [1–2h]","tokens":-6,"kind":"jogo","agenda_item":"ag_2","on_time":false}],
            "cycle":{"acted":true,"todo":false,"thoughts":1,"logs":2,"day_thought":false,"complete":false}}"""
        val TODAY = """{"date":"2026-10-28","day":"QUA","points":50,"grace_minutes":30,"items":[
            {"id":"ag_1","day":"*","start":"0700","end":"0830","label":"TRABALHO","label_kind":"action","label_id":"1","action_name":"TRABALHO","log_id":1,"on_time":true,"state":"done"},
            {"id":"ag_3","day":"*","start":"1100","end":"1720","label":"ESTUDO","label_kind":"action","label_id":"3","action_name":"ESTUDO","state":"now"},
            {"id":"ag_2","day":"QUA","start":"1900","end":"2130","label":"JOGOS","label_kind":"action","label_id":"2","action_name":"JOGOS","log_id":2,"state":"done"}]}"""
        val WEEK = """{"items":[
            {"id":"ag_1","day":"*","start":"0700","end":"0830","label":"TRABALHO"},
            {"id":"ag_3","day":"*","start":"1100","end":"1720","label":"ESTUDO"},
            {"id":"ag_2","day":"QUA","start":"1900","end":"2130","label":"JOGOS"}]}"""
        val JOURNAL = """{"date":"2026-10-28",
            "logs":"2810 0813 2140\n 0813 trabalho [6–8 h]\n 2140 jogos [1–2h]",
            "thoughts":" trabalho [6–8 h] - escrita\n\nQuarta, 28 de Outubro\ndia bom"}"""
        val ACTIONS = """[{"id":"1","name":"TRABALHO"},{"id":"2","name":"JOGOS"},{"id":"3","name":"ESTUDO"}]"""
    }
}
