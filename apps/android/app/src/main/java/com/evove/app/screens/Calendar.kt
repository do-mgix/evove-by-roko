package com.evove.app.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.evove.app.api.Action
import com.evove.app.api.AgendaItem
import com.evove.app.api.Api
import com.evove.app.api.CalendarMonth
import com.evove.app.api.LogEntry
import com.evove.app.sound.Sfx
import com.evove.app.ui.Big
import com.evove.app.ui.DarkScreen
import com.evove.app.ui.Empty
import com.evove.app.ui.Field
import com.evove.app.ui.Grow
import com.evove.app.ui.Icon
import com.evove.app.ui.IconView
import com.evove.app.ui.Ink
import com.evove.app.ui.Key
import com.evove.app.ui.KeyIcon
import com.evove.app.ui.KeyText
import com.evove.app.ui.Label
import com.evove.app.ui.ListRow
import com.evove.app.ui.LocalInk
import com.evove.app.ui.Message
import com.evove.app.ui.Small
import com.evove.app.ui.Tag
import com.evove.app.ui.Ticks
import com.evove.app.ui.Type
import com.evove.app.ui.caps
import com.evove.app.ui.rem
import com.evove.app.ui.remDp
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.ceil
import kotlin.math.floor

private val MONTHS = listOf("janeiro", "fevereiro", "março", "abril", "maio", "junho", "julho", "agosto", "setembro", "outubro", "novembro", "dezembro")
private val WEEKDAYS = listOf("S", "T", "Q", "Q", "S", "S", "D")
private const val CAL_ROW_DP = 48
private const val CAL_PICK = 6

private sealed interface CalPane {
    data object Grid : CalPane
    data class Day(val iso: String) : CalPane
    data class NewEvent(val iso: String) : CalPane
}

/** The month on a zero-scroll DarkScreen: tap a day to see its logs & special
 *  events (paginated) or add a dated event with big icon buttons. */
@Composable
fun CalendarPage(onBack: () -> Unit) {
    val today = remember { LocalDate.now() }
    var year by remember { mutableIntStateOf(today.year) }
    var month by remember { mutableIntStateOf(today.monthValue) }
    var cal by remember { mutableStateOf<CalendarMonth?>(null) }
    var loading by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf<List<String>>(emptyList()) }
    var pane by remember { mutableStateOf<CalPane>(CalPane.Grid) }
    var dayLogs by remember { mutableStateOf<List<LogEntry>>(emptyList()) }
    var actions by remember { mutableStateOf<List<Action>>(emptyList()) }
    var page by remember { mutableIntStateOf(0) }
    var pages by remember { mutableIntStateOf(1) }
    var version by remember { mutableIntStateOf(0) }

    // new special event form
    var label by remember { mutableStateOf("") }
    var action by remember { mutableStateOf<Action?>(null) }
    var pickPage by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val field = remember { FocusRequester() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) { actions = runCatching { Api.actions() }.getOrDefault(emptyList()) }
    LaunchedEffect(year, month, version) {
        loading = true
        message = emptyList()
        try { cal = Api.calendar(year, month) } catch (e: Exception) { message = listOf(e.message ?: "erro") } finally { loading = false }
    }

    fun shiftMonth(delta: Int) {
        Sfx.tap(if (delta < 0) 1 else 3)
        val ym = YearMonth.of(year, month).plusMonths(delta.toLong())
        year = ym.year; month = ym.monthValue
    }

    fun openDay(iso: String) {
        Sfx.tap(6)
        page = 0
        dayLogs = emptyList()
        pane = CalPane.Day(iso)
        scope.launch { dayLogs = runCatching { Api.logsByDate(iso).logs }.getOrDefault(emptyList()) }
    }

    fun openNewEvent(iso: String) {
        Sfx.tap(6)
        label = ""; action = null; pickPage = 0
        pane = CalPane.NewEvent(iso)
    }

    fun back() {
        message = emptyList(); page = 0
        pane = when (val p = pane) {
            is CalPane.NewEvent -> CalPane.Day(p.iso)
            is CalPane.Day -> CalPane.Grid
            CalPane.Grid -> { onBack(); CalPane.Grid }
        }
    }

    BackHandler(enabled = pane != CalPane.Grid) { back() }

    val p = pane
    DarkScreen(
        Ink.agenda, display = 0.14f,
        displayContent = {
            when {
                message.isNotEmpty() -> Message(message)
                p is CalPane.Day -> {
                    val evs = cal?.days?.get(p.iso)?.events.orEmpty()
                    Big(dateLabel(p.iso).ifEmpty { short(p.iso) })
                    Small("${evs.size} eventos · ${dayLogs.size} registros")
                }
                p is CalPane.NewEvent -> {
                    Big("evento especial")
                    Small(short(p.iso) + (action?.let { " · ${it.name}" } ?: ""))
                }
                else -> {
                    Big("${MONTHS[month - 1]} $year")
                    Small("toque um dia · + para evento especial")
                }
            }
        },
        bar = {
            when (p) {
                CalPane.Grid -> {
                    Key({ shiftMonth(-1) }, Modifier.at(1)) { KeyIcon(Icon.LEFT) }
                    Key({ shiftMonth(1) }, Modifier.at(2)) { KeyIcon(Icon.RIGHT) }
                    Key({ Sfx.tap(4); year = today.year; month = today.monthValue }, Modifier.at(4)) { KeyIcon(Icon.CLOCK) }
                    Key({ openNewEvent(today.toString()) }, Modifier.at(5)) { KeyIcon(Icon.PLUS) }
                    Key({ Sfx.tap(0); onBack() }, Modifier.at(6)) { KeyIcon(Icon.CIRCLE, 16.dp) }
                }
                is CalPane.Day -> {
                    Key({ Sfx.tap(0); back() }, Modifier.at(1)) { KeyIcon(Icon.LEFT) }
                    if (pages > 1) Ticks(pages, page, Modifier.at(2)) else Box(Modifier.at(2))
                    Key({ Sfx.tap(2); page = (page + 1) % maxOf(1, pages) }, Modifier.at(3), enabled = pages > 1) { KeyIcon(Icon.DOWN) }
                    Key({ openNewEvent(p.iso) }, Modifier.at(5)) { KeyIcon(Icon.PLUS) }
                    Key({ Sfx.tap(0); onBack() }, Modifier.at(6)) { KeyIcon(Icon.CIRCLE, 16.dp) }
                }
                is CalPane.NewEvent -> {
                    Key({ Sfx.tap(0); back() }, Modifier.at(1, 2)) { KeyIcon(Icon.LEFT) }
                    Key({ Sfx.tap(0); onBack() }, Modifier.at(6)) { KeyIcon(Icon.CIRCLE, 16.dp) }
                }
            }
        },
    ) { info ->
        val ink = LocalInk.current
        when (p) {
            CalPane.Grid -> {
                val c = cal
                if (loading && c == null) Empty("…")
                else if (c != null) {
                    Row(Modifier.fillMaxWidth()) {
                        for (w in WEEKDAYS) BasicText(w, Modifier.weight(1f), style = Type.label.copy(color = ink, textAlign = TextAlign.Center))
                    }
                    val first = LocalDate.of(c.year, c.month, 1)
                    val cells = List(first.dayOfWeek.value - 1) { null } + (1..first.lengthOfMonth()).map { first.withDayOfMonth(it) }
                    for (week in cells.chunked(7)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (d in week + List(7 - week.size) { null }) {
                            if (d == null) { Box(Modifier.weight(1f)); continue }
                            val iso = d.toString()
                            val data = c.days[iso]
                            val future = d.isAfter(today)
                            val hasEvents = (data?.events?.size ?: 0) > 0
                            val hasLogs = (data?.logCount ?: 0) > 0
                            Column(
                                Modifier.weight(1f).aspectRatio(0.95f)
                                    .background(if (hasEvents) ink.copy(alpha = 0.2f) else if (!future) ink.copy(alpha = 0.06f) else Color.Transparent)
                                    .border(if (d == today) 2.dp else 1.dp, if (d == today || hasEvents) ink else ink.copy(alpha = 0.25f))
                                    .clickable { openDay(iso) }
                                    .padding(3.dp),
                                verticalArrangement = Arrangement.SpaceBetween,
                            ) {
                                BasicText("${d.dayOfMonth}", style = Type.row.copy(fontSize = 0.7.rem, color = if (future) Color.White.copy(alpha = 0.55f) else Color.White))
                                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                    if (hasLogs) Box(Modifier.size(5.dp).background(ink, CircleShape))
                                    if (hasEvents) Box(Modifier.size(5.dp).background(Ink.gold, CircleShape))
                                }
                            }
                        }
                    }
                }
            }
            is CalPane.Day -> {
                val evs: List<AgendaItem> = cal?.days?.get(p.iso)?.events.orEmpty()
                val total = evs.size + dayLogs.size
                val perPage = maxOf(1, floor((info.height.value - 20) / (CAL_ROW_DP + 8)).toInt())
                val count = maxOf(1, ceil(total / perPage.toFloat()).toInt())
                if (pages != count) pages = count
                if (page >= count) page = count - 1
                if (total == 0) Empty("nenhum evento ou registro · toque + para agendar")
                val start = page * perPage
                for (i in start until minOf(total, start + perPage)) {
                    if (i < evs.size) {
                        val ev = evs[i]
                        ListRow(null) {
                            IconView(Icon.STAR, Ink.gold, 14.dp)
                            Grow(caps(ev.label))
                            Tag("evento", Ink.gold)
                        }
                    } else {
                        val lg = dayLogs[i - evs.size]
                        ListRow(null) {
                            Tag(clockOf(lg.timestamp))
                            if (lg.agendaItem != null) OnTime(lg.onTime)
                            Grow(logText(lg.content))
                            Tag("+${lg.marks}")
                        }
                    }
                }
            }
            is CalPane.NewEvent -> {
                LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
                Field(label, { label = it }, action?.let { "vazio usa \"${it.name}\"" } ?: "nome do evento", Modifier.focusRequester(field), maxLength = 128)
                val pickPages = maxOf(1, ceil(actions.size / CAL_PICK.toFloat()).toInt())
                Label("ação (opcional) · ${pickPage + 1}/$pickPages")
                for (pair in actions.drop(pickPage * CAL_PICK).take(CAL_PICK).chunked(2)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (a in pair) {
                            Key({ Sfx.tap(7); action = if (action?.id == a.id) null else a }, Modifier.weight(1f).heightIn(min = 2.4.remDp), on = action?.id == a.id) {
                                KeyText(a.name, Type.key.copy(fontSize = 0.66.rem))
                            }
                        }
                        if (pair.size == 1) Box(Modifier.weight(1f))
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val h = Modifier.heightIn(min = 2.8.remDp)
                    Key({ Sfx.tap(2); pickPage = (pickPage + 1) % pickPages }, Modifier.weight(1f).then(h)) { KeyIcon(Icon.RIGHT) }
                    Key({
                        if (busy) return@Key
                        busy = true
                        scope.launch {
                            try {
                                Api.createEvent(p.iso, label.trim().ifEmpty { action?.name ?: "" }, action?.id)
                                Sfx.tap(8)
                                version++
                                pane = CalPane.Day(p.iso)
                            } catch (e: Exception) {
                                message = listOf(e.message ?: "erro")
                            } finally {
                                busy = false
                            }
                        }
                    }, Modifier.weight(4f).then(h), enabled = !busy && (label.isNotBlank() || action != null)) { KeyIcon(Icon.CHECK) }
                }
            }
        }
    }
}
