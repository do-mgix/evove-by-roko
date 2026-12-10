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

/** The redesigned Agenda hub, vv/v schedule, lunar cycles, token history,
 *  converted JSON journal archive, and zero-scroll records. */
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
                path.startsWith("/agenda/day-off") -> """{"date":"2026-10-28","day_off":true}"""
                path.startsWith("/agenda/day") -> DAY
                path == "/agenda/today" -> TODAY
                path == "/agenda" -> WEEK
                path.startsWith("/cycles") -> CYCLES
                path.startsWith("/tokens/history") -> TOKENS
                path == "/journal/docs" -> DOCS
                path == "/journal/docs/conselho" -> CONSELHO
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

    @Test
    fun opensOnBigIconHub() {
        open()
        rule.onNodeWithTag("hub-schedule").assertExists()
        rule.onNodeWithTag("hub-records").assertExists()
        rule.onNodeWithTag("hub-cycles").assertExists()
        rule.onNodeWithTag("hub-tokens").assertExists()
        rule.onNodeWithTag("hub-archive").assertExists()
        shot("agenda-hub")
    }

    @Test
    fun recordsShowTheirTimeAndVvMarks() {
        open()
        rule.onNodeWithTag("hub-records").performClick()
        rule.mainClock.advanceTimeBy(1000)
        rule.onNodeWithText("08:13").assertExists()
        rule.onNodeWithText("21:40").assertExists()
        rule.onNodeWithText("VV").assertExists()
        rule.onNodeWithText("V").assertExists()
        shot("agenda-records-times")
    }

    @Test
    fun listsTodaysSlotsWithVvAndFolga() {
        open()
        rule.onNodeWithTag("hub-schedule").performClick()
        rule.mainClock.advanceTimeBy(1000)
        assertTrue(calls.toString(), calls.any { it == "GET /agenda/today" })
        assertEquals(3, rule.onAllNodesWithTag("slot").fetchSemanticsNodes().size)
        rule.onNodeWithText("agora").assertExists()
        rule.onNodeWithText("11:00–17:20").assertExists()
        rule.onNodeWithText("VV").assertExists()
        shot("agenda-plan-slots")
        rule.onNodeWithTag("day-off").performClick()
        rule.mainClock.advanceTimeBy(500)
        assertTrue(calls.toString(), calls.any { it == "POST /agenda/day-off" })
    }

    @Test
    fun opensANewSlotWithFolgaAndGroups() {
        open()
        rule.onNodeWithTag("hub-schedule").performClick()
        rule.mainClock.advanceTimeBy(1000)
        rule.onNodeWithTag("new-slot").performClick()
        rule.mainClock.advanceTimeBy(1000)
        rule.onNodeWithText("TRABALHO").performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("TREINO").assertExists()
        rule.onNodeWithText("ENTRETENIMENTO").assertExists()
        rule.onNodeWithText("FLG").assertExists()
        rule.onNodeWithTag("slot-start").assertExists()
        shot("agenda-new-slot")
    }

    @Test
    fun lunarCyclesGateAgendaRenewal() {
        open()
        rule.onNodeWithTag("hub-cycles").performClick()
        rule.mainClock.advanceTimeBy(1000)
        rule.onNodeWithText("NOVA AGENDA").assertExists()
        shot("agenda-cycles")
        rule.onNodeWithText("NOVA AGENDA").performClick()
        rule.mainClock.advanceTimeBy(500)
        // Requires editing the agenda in evove before concluding
        rule.onNodeWithTag("cycle-edit-agenda").assertExists()
        shot("agenda-cycle-open")
    }

    @Test
    fun readsTokenHistory() {
        open()
        rule.onNodeWithTag("hub-tokens").performClick()
        rule.mainClock.advanceTimeBy(1000)
        rule.onNodeWithTag("tokens-live").assertExists()
        rule.onNodeWithTag("tokens-archive").assertExists()
        shot("agenda-tokens")
    }

    @Test
    fun readsJsonArchive() {
        open()
        rule.onNodeWithTag("hub-archive").performClick()
        rule.mainClock.advanceTimeBy(1000)
        rule.onNodeWithTag("doc-conselho").assertExists()
        shot("agenda-archive")
        rule.onNodeWithTag("doc-conselho").performClick()
        rule.mainClock.advanceTimeBy(1000)
        rule.onNodeWithText("Ascensão social").assertExists()
        shot("agenda-doc-open")
    }

    @Test
    fun readsTheJournalApart() {
        open()
        rule.onNodeWithTag("hub-records").performClick()
        rule.mainClock.advanceTimeBy(1000)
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
            {"id":1,"timestamp":"28 10 2026 : 08:13:02","content":"TRABALHO [6–8 h]","tokens":4,"agenda_item":"ag_1","on_time":true,"mark":"vv","thought":{"id":9,"content":"escrita"}},
            {"id":2,"timestamp":"28 10 2026 : 21:40:11","content":"JOGOS [1–2h]","tokens":-6,"kind":"jogo","agenda_item":"ag_2","on_time":false,"mark":"v"}],
            "cycle":{"acted":true,"todo":false,"thoughts":1,"logs":2,"day_thought":false,"complete":false}}"""
        val TODAY = """{"date":"2026-10-28","day":"QUA","weekday":"QUA","day_off":false,"points":50,"points_on_time":100,"tokens_day":1,"tokens_on_time":2,"grace_minutes":30,"cycles_due":1,"items":[
            {"id":"ag_1","day":"*","start":"0700","end":"0830","label":"TRABALHO","label_kind":"action","label_id":"1","action_name":"TRABALHO","log_id":1,"on_time":true,"mark":"vv","state":"done"},
            {"id":"ag_3","day":"*","start":"1100","end":"1720","label":"ESTUDO","label_kind":"action","label_id":"3","action_name":"ESTUDO","state":"now"},
            {"id":"ag_2","day":"QUA","start":"1900","end":"2130","label":"JOGOS","label_kind":"action","label_id":"2","action_name":"JOGOS","log_id":2,"on_time":false,"mark":"v","state":"done"}]}"""
        val WEEK = """{"items":[
            {"id":"ag_1","day":"*","start":"0700","end":"0830","label":"TRABALHO"},
            {"id":"ag_3","day":"*","start":"1100","end":"1720","label":"ESTUDO"},
            {"id":"ag_2","day":"QUA","start":"1900","end":"2130","label":"JOGOS"}]}"""
        val CYCLES = """{"items":[
            {"id":1,"title":"NOVA AGENDA","moons":2,"kind":"agenda","due_date":"2026-12-19","days_left":9,"overdue":false,"requires_agenda":true,"agenda_changed":false,"ready":false,"completions":0},
            {"id":2,"title":"CICLO ENTRETENIMENTO","moons":1,"kind":"entertainment","due_date":"2026-12-06","days_left":-4,"overdue":true,"requires_agenda":false,"ready":true,"completions":1}],"reward":100}"""
        val TOKENS = """{"balance":18,"max_tokens":25,"days":[
            {"date":"2026-10-28","gained":4,"spent":6,"net":-2,"entries":[{"id":1,"time":"08:13","action":"TRABALHO","tokens":4,"mark":"vv"}]}],
            "archive":[{"date_raw":"0912","date":"2026-12-09","entries":[{"action":"trabalho","delta":"+10"}],"balances":[{"value":20,"unit":"t"}]}]}"""
        val DOCS = """{"items":[
            {"doc_key":"activedata26","title":"Active Data 26","category":"registros","item_count":207},
            {"doc_key":"conselho","title":"Conselho","category":"notas","item_count":3}],"categories":["registros","rotina","notas","sistema"]}"""
        val CONSELHO = """{"doc_key":"conselho","title":"Conselho","category":"notas","item_count":1,"payload":{"kind":"conselho","items":[{"done":false,"title":"Ascensão social","status":"ESPERA","text":"Conferir vagas"}]}}"""
        val JOURNAL = """{"date":"2026-10-28",
            "logs":"2810 0813 2140\n 0813 trabalho [6–8 h]\n 2140 jogos [1–2h]",
            "thoughts":" trabalho [6–8 h] - escrita\n\nQuarta, 28 de Outubro\ndia bom"}"""
        val ACTIONS = """[{"id":"1","name":"TRABALHO"},{"id":"2","name":"JOGOS"},{"id":"3","name":"ESTUDO"}]"""
    }
}
