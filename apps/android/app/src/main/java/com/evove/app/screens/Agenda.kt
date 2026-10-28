package com.evove.app.screens

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.evove.app.Bus
import com.evove.app.Evove
import com.evove.app.api.Action
import com.evove.app.api.AgendaDay
import com.evove.app.api.AgendaItem
import com.evove.app.api.AgendaToday
import com.evove.app.api.Api
import com.evove.app.api.DayLog
import com.evove.app.api.MediaItem
import com.evove.app.api.MediaTag
import com.evove.app.api.Project
import com.evove.app.api.Todo
import com.evove.app.sound.Sfx
import com.evove.app.ui.Big
import com.evove.app.ui.DarkScreen
import com.evove.app.ui.Empty
import com.evove.app.ui.Field
import com.evove.app.ui.Grow
import com.evove.app.ui.HomeKey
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
import com.evove.app.ui.Mono
import com.evove.app.ui.Small
import com.evove.app.ui.Stats
import com.evove.app.ui.Tag
import com.evove.app.ui.Ticks
import com.evove.app.ui.Type
import com.evove.app.ui.caps
import com.evove.app.ui.dashed
import com.evove.app.ui.rem
import com.evove.app.ui.remDp
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.ceil
import kotlin.math.floor

// The agenda in two parts. The first is the day's records, a vertical list of
// what was done, each waiting for a thought, and at its end the thought of the
// day: the cycle — act, to-do, a thought on every act, the thought of the day —
// is complete only when every record carries its thought. The second part holds
// the day's schedule, then the to-dos, then the projects. Nothing scrolls:
// lists turn pages. The thought of a leisure record can carry a title — the
// series, the game — picked from the profile's titles, which the second part
// also lists.
//
// The schedule is the journal's agenda: slots of the day, each an action from
// a time to a time, on every day or on some weekdays. The act that fills a slot
// costs no energy and pays points; made inside it, or within half an hour of
// its end, its record wears the mark of being on time.

private const val ROW_DP = 50
private const val PICK = 6
// titles offered on a thought before searching
private const val CHIPS = 4

// the media kinds, as the server names them
private val KIND_LABEL = linkedMapOf("serie" to "série", "filme" to "filme", "jogo" to "jogo", "leitura" to "leitura", "musica" to "música", "video" to "vídeo")
private val STATUSES = listOf("ativo", "fila", "finalizado", "retirado", "morto")

private sealed interface Pane {
    data object List : Pane
    data class Thought(val log: DayLog?) : Pane
    data class PickTitle(val log: DayLog, val kind: String) : Pane
    data object Titles : Pane
    data class TitleOpen(val item: MediaItem) : Pane
    data class Journal(val journal: com.evove.app.api.Journal) : Pane
    data object NewSlot : Pane
    data class SlotOpen(val item: AgendaItem, val fromWeek: Boolean = false) : Pane
    data object Week : Pane
    data class TodoOpen(val todo: Todo) : Pane
    data object NewTodo : Pane
    data class ProjectOpen(val project: Project) : Pane
    data object NewProject : Pane
}

private sealed interface Entry {
    data class Log(val log: DayLog) : Entry
    data object Day : Entry
    data class Heading(val text: String) : Entry
    data class TodoItem(val todo: Todo) : Entry
    data class ProjectItem(val project: Project) : Entry
    data class SlotItem(val item: AgendaItem) : Entry
    data class WeekRow(val count: Int) : Entry
    data class Add(val what: String) : Entry
}

private val WEEK = listOf("seg", "ter", "qua", "qui", "sex", "sáb", "dom")
// the weekdays as the server names them
private val DAYS = listOf("SEG", "TER", "QUA", "QUI", "SEX", "SAB", "DOM")

/** "0730" → "07:30". */
private fun clock(hhmm: String?): String {
    val d = hhmm?.filter { it.isDigit() } ?: return ""
    if (d.length !in 3..4) return ""
    val p = d.padStart(4, '0')
    return p.take(2) + ":" + p.drop(2)
}

/** "07:30–09:00", or the start alone. */
private fun span(it: AgendaItem): String = listOf(clock(it.start), clock(it.end)).filter { t -> t.isNotEmpty() }.joinToString("–")

/** "todo dia", "qua", or the date of a dated item. */
private fun daysOf(it: AgendaItem): String = when {
    it.date != null -> short(it.date)
    it.day == "*" || it.day == null -> "todo dia"
    else -> WEEK.getOrNull(DAYS.indexOf(it.day)) ?: it.day.lowercase()
}

private fun slotName(it: AgendaItem): String = it.actionName ?: it.label

/** "seg 20/10". */
fun dateLabel(iso: String?): String {
    val d = runCatching { LocalDate.parse(iso) }.getOrNull() ?: return ""
    return "${WEEK[d.dayOfWeek.value - 1]} ${d.dayOfMonth.toString().padStart(2, '0')}/${d.monthValue.toString().padStart(2, '0')}"
}

/** "20/10" of an ISO date. */
fun short(iso: String?): String = if (iso == null || iso.length < 10) "" else iso.substring(8, 10) + "/" + iso.substring(5, 7)

private fun hours(seconds: Long): String = when {
    seconds < 3600 -> "${seconds / 60}min"
    seconds < 86400 -> "${seconds / 3600}h"
    else -> "${seconds / 86400}d ${(seconds % 86400) / 3600}h"
}

@Composable
fun AgendaScreen(onHome: () -> Unit, onCalendar: () -> Unit, onLogs: (LogsAt) -> Unit) {
    var plan by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf<Pane>(Pane.List) }
    var offset by remember { mutableIntStateOf(0) }
    var day by remember { mutableStateOf<AgendaDay?>(null) }
    var todos by remember { mutableStateOf<List<Todo>>(emptyList()) }
    var projects by remember { mutableStateOf<List<Project>>(emptyList()) }
    var actions by remember { mutableStateOf<List<Action>>(emptyList()) }
    // the schedule: today's slots, with their state, and every one of the week
    var today by remember { mutableStateOf<AgendaToday?>(null) }
    var schedule by remember { mutableStateOf<List<AgendaItem>>(emptyList()) }
    var weekPage by remember { mutableIntStateOf(0) }
    // a slot being made: its action, its times (HHMM), its weekdays (none = every day)
    var slotAction by remember { mutableStateOf<Action?>(null) }
    var slotStart by remember { mutableStateOf("") }
    var slotEnd by remember { mutableStateOf("") }
    var slotDays by remember { mutableStateOf<Set<String>>(emptySet()) }
    // the journal read as records alone, or as what was thought
    var journalLogs by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<List<String>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(0) }
    var pages by remember { mutableIntStateOf(1) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    // what is being written
    var draft by remember { mutableStateOf("") }
    // the title the thought is about, and the titles of each kind as loaded
    var tag by remember { mutableStateOf<MediaTag?>(null) }
    var titles by remember { mutableStateOf<Map<String, List<MediaItem>>>(emptyMap()) }
    var query by remember { mutableStateOf("") }
    // the titles' list: the kind shown (null for all), its page
    var titleKind by remember { mutableStateOf<String?>(null) }
    var allTitles by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var titlePage by remember { mutableIntStateOf(0) }
    var title by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf<List<String>>(emptyList()) }
    var deadline by remember { mutableStateOf("") }
    var projectId by remember { mutableStateOf<String?>(null) }
    var pickPage by remember { mutableIntStateOf(0) }
    // the project a to-do was opened or made from, to go back to
    var from by remember { mutableStateOf<Project?>(null) }
    val field = remember { FocusRequester() }

    suspend fun loadDay() {
        try { day = Api.agendaDay(offset) } catch (e: Exception) { message = listOf(e.message ?: "erro") }
    }
    suspend fun loadPlan() {
        try {
            val a = scope.async { Api.agendaToday() }
            val w = scope.async { Api.agendaItems() }
            val t = scope.async { Api.todos() }
            val p = scope.async { Api.projects() }
            today = a.await(); schedule = w.await(); todos = t.await(); projects = p.await()
        } catch (e: Exception) { message = listOf(e.message ?: "erro") }
    }

    suspend fun loadTitles(kind: String) {
        try { titles = titles + (kind to Api.media(kind).items) } catch (e: Exception) { message = listOf(e.message ?: "erro") }
    }
    suspend fun loadAllTitles() {
        try { allTitles = Api.media(titleKind).items } catch (e: Exception) { message = listOf(e.message ?: "erro") }
    }

    LaunchedEffect(Unit) {
        val a = scope.async { loadDay() }
        val b = scope.async { loadPlan() }
        a.await(); b.await()
        Sfx.powerOn()
    }
    var lastLogs by remember { mutableIntStateOf(Bus.logs) }
    LaunchedEffect(Bus.logs) {
        if (Bus.logs != lastLogs) {
            lastLogs = Bus.logs; loadDay()
            today = runCatching { Api.agendaToday() }.getOrDefault(today)
        }
    }

    fun press(n: Int = 0) = Sfx.tap(n)
    fun back() {
        message = emptyList()
        val now = mode
        if (now is Pane.PickTitle) { mode = Pane.Thought(now.log); return }
        if (now is Pane.TitleOpen) { mode = Pane.Titles; scope.launch { loadAllTitles() }; return }
        if (now is Pane.SlotOpen && now.fromWeek) { mode = Pane.Week; return }
        val p = from
        mode = if (p != null && mode !is Pane.ProjectOpen) Pane.ProjectOpen(projects.find { it.id == p.id } ?: p) else Pane.List
        if (mode == Pane.List) from = null
    }
    /** What an entity said about it, when it moved the story. */
    fun heard(lines: List<com.evove.app.api.Line>) {
        if (lines.isEmpty()) return
        message = lines.map { it.text }
        Evove.refresh()
    }
    fun newTodo(project: Project?) {
        press(6)
        deadline = ""
        title = ""; chosen = emptyList(); projectId = project?.id; pickPage = 0
        from = project
        mode = Pane.NewTodo
        if (actions.isEmpty()) scope.launch { actions = runCatching { Api.actions() }.getOrDefault(emptyList()) }
    }
    fun fail(e: Exception) { message = listOf(e.message ?: "erro") }

    fun newSlot() {
        press(6)
        slotAction = null; slotStart = ""; slotEnd = ""; slotDays = emptySet(); pickPage = 0
        from = null
        mode = Pane.NewSlot
        if (actions.isEmpty()) scope.launch { actions = runCatching { Api.actions() }.getOrDefault(emptyList()) }
    }

    /** Asks a time; answers it as HHMM. */
    fun pickTime(current: String, onPicked: (String) -> Unit) {
        val d = current.padStart(4, '0')
        val now = LocalTime.now()
        val h = if (current.isEmpty()) now.hour else d.take(2).toInt()
        val m = if (current.isEmpty()) 0 else d.drop(2).toInt()
        TimePickerDialog(context, { _, hh, mm -> onPicked(hh.toString().padStart(2, '0') + mm.toString().padStart(2, '0')) }, h, m, true).show()
    }

    fun pickDate(onPicked: (String) -> Unit) {
        val now = LocalDate.now()
        DatePickerDialog(context, { _, y, m, d -> onPicked(LocalDate.of(y, m + 1, d).toString()) }, now.year, now.monthValue - 1, now.dayOfMonth).show()
    }

    fun openThought(log: DayLog?) {
        press(6)
        mode = Pane.Thought(log)
        draft = (if (log != null) log.thought?.content else day?.dayThought?.content) ?: ""
        tag = if (log != null) log.thought?.media ?: if (log.thought == null) log.mediaHint else null else null
        val kind = log?.kind
        if (kind != null && kind !in titles) scope.launch { loadTitles(kind) }
    }

    fun openItem(it: Entry) {
        when (it) {
            is Entry.Log -> openThought(it.log)
            Entry.Day -> openThought(null)
            is Entry.TodoItem -> { press(6); from = null; mode = Pane.TodoOpen(it.todo) }
            is Entry.ProjectItem -> { press(6); mode = Pane.ProjectOpen(it.project) }
            is Entry.SlotItem -> { press(6); from = null; mode = Pane.SlotOpen(it.item) }
            is Entry.WeekRow -> { press(5); weekPage = 0; mode = Pane.Week }
            is Entry.Add -> when (it.what) {
                "slot" -> newSlot()
                "todo" -> newTodo(null)
                else -> {
                    press(6)
                    deadline = ""
                    title = ""
                    mode = Pane.NewProject
                }
            }
            is Entry.Heading -> {}
        }
    }

    fun busyRun(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() } catch (e: Exception) { fail(e) } finally { busy = false }
        }
    }

    BackHandler(enabled = mode != Pane.List) { back() }

    val m = mode
    val cycle = day?.cycle
    DarkScreen(
        Ink.agenda, display = 0.15f,
        displayContent = {
            when {
                message.isNotEmpty() -> Message(message)
                m is Pane.Thought -> {
                    Big(m.log?.content ?: "thought do dia")
                    Small(tag?.let { "sobre ${it.title}" } ?: if (m.log != null) "o que você pensa disso?" else "feche o ciclo do dia")
                }
                m is Pane.PickTitle -> { Big(KIND_LABEL[m.kind] ?: m.kind); Small("escolha o título, ou crie um") }
                m is Pane.Titles -> {
                    Big("títulos")
                    Small("${titleKind?.let { KIND_LABEL[it] } ?: "todos"} · ${allTitles.count { it.status == "ativo" }} ativos · ${allTitles.size} no total")
                }
                m is Pane.TitleOpen -> {
                    val t = m.item
                    Big(t.title)
                    Small("${KIND_LABEL[t.kind] ?: t.kind} · ${t.status}" + (t.note?.let { " · $it" } ?: ""))
                }
                m is Pane.Journal -> { Big("journal"); Small("${dateLabel(day?.date)} · ${if (journalLogs) "logs" else "thoughts"}") }
                m is Pane.NewSlot -> {
                    Big(slotAction?.name ?: "novo horário")
                    Small(listOf(
                        if (slotStart.isEmpty()) "início?" else clock(slotStart) + (if (slotEnd.isEmpty()) "" else "–" + clock(slotEnd)),
                        if (slotDays.isEmpty() || slotDays.size == 7) "todo dia" else DAYS.filter { it in slotDays }.joinToString(" ") { WEEK[DAYS.indexOf(it)] },
                    ).joinToString(" · "))
                }
                m is Pane.SlotOpen -> {
                    Big(slotName(m.item))
                    Small("${span(m.item).ifEmpty { "sem horário" }} · ${daysOf(m.item)}")
                }
                m is Pane.Week -> { Big("semana"); Small("${schedule.size} ${if (schedule.size == 1) "horário" else "horários"} · o ato no horário poupa o hp") }
                m is Pane.TodoOpen -> {
                    val t = m.todo
                    Big(t.title)
                    Small(buildString {
                        projects.find { it.id == t.projectId }?.let { append(it.name).append(" · ") }
                        append(if (t.done) "concluído · +${t.reward} pts" else "${t.actions.count { it.acted }}/${t.actions.size} ações")
                        if (t.deadline != null) append(" · até ${short(t.deadline)}")
                        if (t.late) append(" · atrasado")
                    })
                }
                m is Pane.NewTodo -> {
                    Big("novo to-do")
                    val pn = projects.find { it.id == projectId }?.name
                    Small("${chosen.size} ${if (chosen.size == 1) "ação" else "ações"}" + (pn?.let { " · $it" } ?: "") + (if (deadline.isNotEmpty()) " · até ${short(deadline)}" else ""))
                }
                m is Pane.ProjectOpen -> {
                    val p = m.project
                    Big(p.name)
                    Small((if (p.emblem) (if (p.outcome == "completed") "emblema · completado" else "emblema · finalizado") else if (p.active) "ativo" else "desativado") +
                        " · ${p.stats.todosDone}/${p.stats.todos} to-dos")
                }
                m is Pane.NewProject -> { Big("novo projeto"); if (deadline.isNotEmpty()) Small("até ${short(deadline)}") }
                !plan -> {
                    Big(if (offset == 0) "hoje" else dateLabel(day?.date))
                    if (cycle != null) Small(if (cycle.complete) "ciclo completo" else "${cycle.thoughts}/${cycle.logs} thoughts · ${if (cycle.dayThought) "dia escrito" else "dia aberto"}")
                }
                else -> {
                    Big("plano")
                    val slots = today?.items ?: emptyList()
                    Small("${slots.count { it.state == "done" }}/${slots.size} horários · ${todos.count { !it.done }} abertos · ${projects.count { !it.emblem }} projetos")
                }
            }
        },
        bar = {
            fun nextPage() { press(2); page = (page + 1) % pages; Sfx.powerOn() }
            fun setPart(p: Boolean) {
                press(4); plan = p; page = 0; message = emptyList(); mode = Pane.List
                if (p) scope.launch { loadPlan() }
                Sfx.powerOn()
            }
            if (m != Pane.List) {
                Key({ press(0); back() }, Modifier.at(1, 2)) { KeyIcon(Icon.LEFT) }
            } else if (!plan) {
                fun shift(delta: Int) {
                    press(if (delta < 0) 1 else 3)
                    offset = minOf(0, offset + delta); page = 0
                    scope.launch { loadDay() }
                }
                Key({ shift(-1) }, Modifier.at(1)) { KeyIcon(Icon.LEFT) }
                Key({ shift(1) }, Modifier.at(2), enabled = offset < 0) { KeyIcon(Icon.RIGHT) }
                Key(::nextPage, Modifier.at(3), enabled = pages > 1) { KeyIcon(Icon.DOWN) }
                Key({
                    val d = day ?: return@Key
                    press(5)
                    scope.launch {
                        try { mode = Pane.Journal(Api.journal(d.date)) } catch (e: Exception) { fail(e) }
                    }
                }, Modifier.at(4).testTag("journal")) { KeyIcon(Icon.BOOK) }
                Key({ setPart(true) }, Modifier.at(5).testTag("plan")) { KeyIcon(Icon.TASK) }
            } else {
                Key({ press(1); onCalendar() }, Modifier.at(1)) { KeyIcon(Icon.CALENDAR) }
                if (pages > 1) Ticks(pages, page, Modifier.at(2)) else Box(Modifier.at(2))
                Key(::nextPage, Modifier.at(3), enabled = pages > 1) { KeyIcon(Icon.DOWN) }
                Key({ setPart(false) }, Modifier.at(4)) { KeyIcon(Icon.LIST) }
                Key({
                    press(5); mode = Pane.Titles; titlePage = 0
                    scope.launch { loadAllTitles() }
                }, Modifier.at(5).testTag("titles")) { KeyIcon(Icon.EYE) }
            }
            HomeKey { press(0); onHome() }
        },
    ) { info ->
        val ink = LocalInk.current
        when (m) {
            is Pane.Thought -> {
                LaunchedEffect(m) { runCatching { field.requestFocus() } }
                Field(draft, { draft = it }, "escreva…", Modifier.weight(1f).heightIn(min = 6.remDp).focusRequester(field), singleLine = false)
                val kind = m.log?.kind
                if (m.log != null && kind != null) {
                    // the title is a tag: one tap puts it on, another takes it off
                    val offered = (listOfNotNull(tag?.let { t -> titles[kind]?.find { it.id == t.id } })
                        + (titles[kind] ?: emptyList()).filter { it.status == "ativo" || it.last != null })
                        .distinctBy { it.id }.take(CHIPS)
                    Label("título · ${KIND_LABEL[kind] ?: kind}")
                    for (pair in offered.chunked(2)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (t in pair) {
                                Key({ press(7); tag = if (tag?.id == t.id) null else MediaTag(t.id, t.kind, t.title, t.status) },
                                    Modifier.weight(1f).heightIn(min = 2.4.remDp), on = tag?.id == t.id) {
                                    KeyText(t.title, Type.key.copy(fontSize = 0.68.rem))
                                }
                            }
                            if (pair.size == 1) Box(Modifier.weight(1f))
                        }
                    }
                    Key({ press(6); query = ""; mode = Pane.PickTitle(m.log, kind) }, Modifier.fillMaxWidth().heightIn(min = 2.4.remDp), ghost = true) {
                        KeyIcon(Icon.PLUS, 16.dp); KeyText(if (offered.isEmpty()) "título" else "outro título", Type.key.copy(fontSize = 0.68.rem))
                    }
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 2.8.remDp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Key({ draft = "" }, Modifier.weight(1f).heightIn(min = 2.8.remDp)) { KeyIcon(Icon.CROSS) }
                    val log = m.log
                    if (log != null) {
                        val at = day?.offset ?: 0
                        Key({ press(1); onLogs(LogsAt(at, log.id)) }, Modifier.weight(1f).heightIn(min = 2.8.remDp)) { KeyIcon(Icon.PENCIL) }
                        CompositionLocalProvider(LocalInk provides Ink.danger) {
                            Key({ press(0); onLogs(LogsAt(at, log.id, delete = true)) }, Modifier.weight(1f).heightIn(min = 2.8.remDp)) { KeyIcon(Icon.TRASH) }
                        }
                    } else {
                        Box(Modifier.weight(1f))
                        Box(Modifier.weight(1f))
                    }
                    Key({
                        val d = day ?: return@Key
                        busyRun {
                            val said = Api.setThought(d.date, draft, m.log?.id, if (m.log != null) tag?.id else null)
                            press(8)
                            loadDay()
                            m.log?.kind?.let { loadTitles(it) }
                            mode = Pane.List
                            val done = day?.cycle?.complete == true
                            val media = said.media
                            message = when {
                                done -> listOf("ciclo completo")
                                media != null && media.canPatch -> listOf(media.title, "${media.days} dias · pode virar patch em títulos")
                                else -> emptyList()
                            }
                            if (done) Sfx.gains()
                            heard(said.lines)
                        }
                    }, Modifier.weight(3f).heightIn(min = 2.8.remDp), enabled = !busy) { KeyIcon(Icon.CHECK) }
                }
            }
            is Pane.PickTitle -> {
                LaunchedEffect(m) { runCatching { field.requestFocus() } }
                val all = titles[m.kind] ?: emptyList()
                val q = query.trim()
                val found = (if (q.isEmpty()) all else all.filter { it.title.contains(q, ignoreCase = true) }).take(PICK)
                Field(query, { query = it }, "buscar ou criar", Modifier.focusRequester(field), maxLength = 160)
                if (found.isEmpty()) Empty(if (q.isEmpty()) "nenhum título ainda" else "nenhum com \"$q\"")
                for (pair in found.chunked(2)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (t in pair) {
                            Key({ press(7); tag = MediaTag(t.id, t.kind, t.title, t.status); mode = Pane.Thought(m.log) },
                                Modifier.weight(1f).heightIn(min = 2.6.remDp), on = tag?.id == t.id) {
                                KeyText(t.title, Type.key.copy(fontSize = 0.68.rem))
                            }
                        }
                        if (pair.size == 1) Box(Modifier.weight(1f))
                    }
                }
                val exact = all.any { it.title.equals(q, ignoreCase = true) }
                Key({
                    busyRun {
                        val made = Api.createMedia(m.kind, q)
                        press(8)
                        loadTitles(m.kind)
                        tag = MediaTag(made.id, made.kind, made.title, made.status)
                        mode = Pane.Thought(m.log)
                    }
                }, Modifier.fillMaxWidth().heightIn(min = 2.8.remDp), enabled = !busy && q.isNotEmpty() && !exact) {
                    KeyIcon(Icon.PLUS, 16.dp); KeyText(if (q.isEmpty()) "criar título" else "criar \"$q\"", Type.key.copy(fontSize = 0.7.rem))
                }
            }
            Pane.Titles -> {
                val perPage = maxOf(1, floor((info.height.value - 64) / (ROW_DP + 8)).toInt())
                val count = maxOf(1, ceil(allTitles.size / perPage.toFloat()).toInt())
                if (titlePage >= count) titlePage = count - 1
                if (allTitles.isEmpty()) Empty("nenhum título · eles nascem nos thoughts")
                for (t in allTitles.drop(titlePage * perPage).take(perPage)) {
                    ListRow({ press(6); mode = Pane.TitleOpen(t) }, Modifier.alpha(if (t.status == "ativo") 1f else 0.6f)) {
                        if (titleKind == null) Tag(KIND_LABEL[t.kind] ?: t.kind)
                        Grow(t.title)
                        if (t.patchActionId != null) IconView(Icon.TREE, ink, 14.dp)
                        else if (t.canPatch) IconView(Icon.STAR, ink, 14.dp)
                        if (t.days > 0) Tag("${t.days}d")
                        Tag(t.status)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val h = Modifier.heightIn(min = 2.8.remDp)
                    Key({
                        press(4)
                        val keys = listOf<String?>(null) + KIND_LABEL.keys
                        titleKind = keys[(keys.indexOf(titleKind) + 1) % keys.size]
                        titlePage = 0
                        scope.launch { loadAllTitles() }
                    }, Modifier.weight(3f).then(h)) { KeyText(titleKind?.let { KIND_LABEL[it] } ?: "todos") }
                    if (count > 1) Ticks(count, titlePage, Modifier.weight(1f)) else Box(Modifier.weight(1f))
                    Key({ press(2); titlePage = (titlePage + 1) % count }, Modifier.weight(1f).then(h), enabled = count > 1) { KeyIcon(Icon.DOWN) }
                }
            }
            is Pane.TitleOpen -> {
                val t = m.item
                Stats(buildList {
                    add("thoughts · dias" to "${t.uses} · ${t.days}")
                    t.last?.let { add("último" to dateLabel(it)) }
                    t.finishedAt?.let { add("finalizado" to short(it)) }
                    add("patch" to when {
                        t.patchActionId != null -> "é um patch"
                        t.canPatch -> "pode virar"
                        else -> "após 3 dias"
                    })
                })
                Label("status")
                for (row in STATUSES.chunked(3)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (st in row) {
                            Key({ busyRun { mode = Pane.TitleOpen(Api.setMediaStatus(t.id, st)); press(5); titles = titles - t.kind } },
                                Modifier.weight(1f).heightIn(min = 2.6.remDp), on = t.status == st, enabled = !busy) {
                                KeyText(st, Type.key.copy(fontSize = 0.68.rem))
                            }
                        }
                        repeat(3 - row.size) { Box(Modifier.weight(1f)) }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val h = Modifier.heightIn(min = 2.8.remDp)
                    CompositionLocalProvider(LocalInk provides Ink.danger) {
                        Key({ busyRun { Api.deleteMedia(t.id); press(0); titles = titles - t.kind; back() } }, Modifier.weight(1f).then(h), enabled = !busy) { KeyIcon(Icon.TRASH) }
                    }
                    Box(Modifier.weight(1f))
                    Key({
                        busyRun {
                            val r = Api.patchMedia(t.id)
                            Sfx.gains()
                            Bus.bumpUser()
                            mode = Pane.TitleOpen(r.media)
                            message = listOf("patch", "${KIND_LABEL[t.kind] ?: t.kind} · ${t.title} tem ação própria")
                        }
                    }, Modifier.weight(3f).then(h), enabled = !busy && t.canPatch) { KeyIcon(Icon.TREE); KeyText("virar patch") }
                }
            }
            is Pane.Journal -> {
                // read apart: the records alone, or only what was thought
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (logs in listOf(false, true)) Key({ press(4); journalLogs = logs }, Modifier.weight(1f).heightIn(min = 2.6.remDp).testTag(if (logs) "journal-logs" else "journal-thoughts"), on = journalLogs == logs) {
                        KeyText(if (logs) "logs" else "thoughts", Type.key.copy(fontSize = 0.7.rem))
                    }
                }
                val j = m.journal
                BasicText(
                    if (journalLogs) j.logs.ifEmpty { "nada registrado neste dia" } else j.thoughts.ifEmpty { "nenhum thought neste dia" },
                    Modifier.weight(1f).fillMaxWidth().border(1.5.dp, ink).padding(0.7.remDp),
                    style = TextStyle(fontFamily = Mono, fontSize = 0.75.rem, lineHeight = 1.5.rem * 0.75f, color = Color.White),
                    overflow = TextOverflow.Clip,
                )
            }
            Pane.NewSlot -> {
                val pickPages = maxOf(1, ceil(actions.size / PICK.toFloat()).toInt())
                Label("ação · ${pickPage + 1}/$pickPages")
                for (pair in actions.drop(pickPage * PICK).take(PICK).chunked(2)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (a in pair) {
                            Key({ press(7); slotAction = if (slotAction?.id == a.id) null else a }, Modifier.weight(1f).heightIn(min = 2.6.remDp), on = slotAction?.id == a.id) {
                                KeyText(a.name, Type.key.copy(fontSize = 0.68.rem))
                            }
                        }
                        if (pair.size == 1) Box(Modifier.weight(1f))
                    }
                }
                Label("dias · nenhum é todo dia")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    DAYS.forEachIndexed { i, d ->
                        Key({ press(7); slotDays = if (d in slotDays) slotDays - d else slotDays + d }, Modifier.weight(1f).heightIn(min = 2.4.remDp), on = d in slotDays) {
                            KeyText(WEEK[i], Type.key.copy(fontSize = 0.6.rem))
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val h = Modifier.heightIn(min = 2.8.remDp)
                    Key({ press(2); pickPage = (pickPage + 1) % pickPages }, Modifier.weight(1f).then(h)) { KeyIcon(Icon.RIGHT) }
                    Key({ pickTime(slotStart) { slotStart = it } }, Modifier.weight(2f).then(h).testTag("slot-start"), on = slotStart.isNotEmpty()) {
                        KeyIcon(Icon.CLOCK, 16.dp); KeyText(clock(slotStart).ifEmpty { "de" }, Type.key.copy(fontSize = 0.68.rem))
                    }
                    Key({ pickTime(slotEnd.ifEmpty { slotStart }) { slotEnd = it } }, Modifier.weight(2f).then(h), on = slotEnd.isNotEmpty()) {
                        KeyText(clock(slotEnd).ifEmpty { "até" }, Type.key.copy(fontSize = 0.68.rem))
                    }
                    Key({
                        val a = slotAction ?: return@Key
                        busyRun {
                            // a slot per weekday chosen; none, or all seven, is every day
                            val days = if (slotDays.isEmpty() || slotDays.size == 7) listOf("*") else DAYS.filter { it in slotDays }
                            for (d in days) Api.createSlot(slotStart, slotEnd, d, a.id, a.name)
                            press(8); loadPlan()
                            mode = Pane.List
                            val on = days.first() == "*" || today?.day in days
                            message = listOf(a.name, if (on) "na agenda de hoje · ${clock(slotStart)}" else "agendado · ${days.joinToString(" ") { WEEK[DAYS.indexOf(it)] }}")
                        }
                    }, Modifier.weight(2f).then(h), enabled = !busy && slotAction != null && slotStart.isNotEmpty()) { KeyIcon(Icon.CHECK) }
                }
            }
            is Pane.SlotOpen -> {
                val t = m.item
                val points = today?.points ?: 50
                Stats(buildList {
                    add("horário" to span(t).ifEmpty { "sem horário" })
                    add("dias" to daysOf(t))
                    if (t.state != null) add("hoje" to when (t.state) {
                        "done" -> if (t.onTime) "feito no horário" else "feito fora do horário"
                        "now" -> "agora · até ${clock(t.end ?: t.start)} +${today?.graceMinutes ?: 30}min"
                        "missed" -> "passou"
                        else -> "mais tarde"
                    })
                    add("ao registrar" to "+$points pontos · hp poupado")
                })
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val h = Modifier.heightIn(min = 2.8.remDp)
                    val id = t.id
                    CompositionLocalProvider(LocalInk provides Ink.danger) {
                        Key({
                            if (id == null) return@Key
                            busyRun { Api.deleteAgendaItem(id); press(0); loadPlan(); mode = if (m.fromWeek) Pane.Week else Pane.List }
                        }, Modifier.weight(1f).then(h), enabled = !busy && id != null) { KeyIcon(Icon.TRASH) }
                    }
                    Box(Modifier.weight(4f))
                }
            }
            Pane.Week -> {
                // every slot: every day's first, then by weekday, each by its start
                val all = schedule.sortedWith(compareBy({ it.date ?: "" }, { if (it.day == "*") -1 else DAYS.indexOf(it.day) }, { clock(it.start) }))
                val perPage = maxOf(1, floor((info.height.value - 64) / (ROW_DP + 8)).toInt())
                val count = maxOf(1, ceil(all.size / perPage.toFloat()).toInt())
                if (weekPage >= count) weekPage = count - 1
                if (all.isEmpty()) Empty("nenhum horário · crie um no plano")
                for (t in all.drop(weekPage * perPage).take(perPage)) {
                    ListRow({ press(6); mode = Pane.SlotOpen(today?.items?.find { it.id == t.id } ?: t, fromWeek = true) }) {
                        Tag(daysOf(t))
                        Grow(slotName(t))
                        if (span(t).isNotEmpty()) Tag(span(t))
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val h = Modifier.heightIn(min = 2.8.remDp)
                    Key({ newSlot() }, Modifier.weight(3f).then(h)) { KeyIcon(Icon.PLUS, 16.dp); KeyText("horário") }
                    if (count > 1) Ticks(count, weekPage, Modifier.weight(1f)) else Box(Modifier.weight(1f))
                    Key({ press(2); weekPage = (weekPage + 1) % count }, Modifier.weight(1f).then(h), enabled = count > 1) { KeyIcon(Icon.DOWN) }
                }
            }
            is Pane.TodoOpen -> {
                val t = m.todo
                Label("ações")
                if (t.actions.isEmpty()) Empty("sem ações")
                for (a in t.actions) ListRow(null, Modifier.alpha(if (a.acted) 1f else 0.55f)) {
                    IconView(if (a.acted) Icon.CHECK else Icon.CIRCLE, if (a.acted) ink else Color.White.copy(alpha = 0.5f), 14.dp)
                    Grow(a.name)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Key({ busyRun { press(0); runCatching { Api.deleteTodo(t.id) }; loadPlan(); back() } }, Modifier.weight(1f).heightIn(min = 2.8.remDp)) { KeyIcon(Icon.TRASH) }
                    if (!t.done) {
                        Box(Modifier.weight(2f))
                        Key({
                            busyRun {
                                val r = Api.completeTodo(t.id)
                                Sfx.gains()
                                Bus.bumpUser()
                                loadPlan(); loadDay()
                                back()
                                message = listOf("+${r.reward} pontos", if (r.late) "concluído com atraso" else "concluído")
                            }
                        }, Modifier.weight(3f).heightIn(min = 2.8.remDp), enabled = !busy) { KeyIcon(Icon.CHECK); KeyText("concluir") }
                    }
                }
            }
            is Pane.NewTodo -> {
                LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
                Field(title, { title = it }, "título", Modifier.focusRequester(field), maxLength = 128)
                val pickPages = maxOf(1, ceil(actions.size / PICK.toFloat()).toInt())
                Label("ações · ${pickPage + 1}/$pickPages")
                for (pair in actions.drop(pickPage * PICK).take(PICK).chunked(2)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (a in pair) {
                            Key({ press(7); chosen = if (a.id in chosen) chosen - a.id else chosen + a.id }, Modifier.weight(1f).heightIn(min = 2.6.remDp), on = a.id in chosen) {
                                KeyText(a.name, Type.key.copy(fontSize = 0.68.rem))
                            }
                        }
                        if (pair.size == 1) Box(Modifier.weight(1f))
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val h = Modifier.heightIn(min = 2.8.remDp)
                    Key({ press(2); pickPage = (pickPage + 1) % pickPages }, Modifier.weight(1f).then(h)) { KeyIcon(Icon.RIGHT) }
                    Key({ pickDate { deadline = it } }, Modifier.weight(1f).then(h), on = deadline.isNotEmpty()) { KeyIcon(Icon.FLAG, 16.dp) }
                    Key({
                        press(7)
                        val open = projects.filter { !it.emblem }
                        val i = open.indexOfFirst { it.id == projectId }
                        projectId = open.getOrNull(i + 1)?.id
                    }, Modifier.weight(1f).then(h), on = projectId != null) { KeyIcon(Icon.LIST) }
                    Key({
                        busyRun {
                            val said = Api.createTodo(title, chosen, deadline.ifEmpty { null }, projectId)
                            press(8); loadPlan()
                            val p = from
                            mode = if (p != null) Pane.ProjectOpen(projects.find { it.id == p.id } ?: p) else Pane.List
                            heard(said.lines)
                        }
                    }, Modifier.weight(3f).then(h), enabled = !busy && title.isNotBlank()) { KeyIcon(Icon.CHECK) }
                }
            }
            is Pane.ProjectOpen -> {
                // a project is its to-dos: they are listed in it, and made from it
                val p = m.project
                val its = todos.filter { it.projectId == p.id }
                Stats(buildList {
                    add("tempo ativo" to "${hours(p.stats.activeSeconds)} · parado ${hours(p.stats.inactiveSeconds)}")
                    add("ações · marcas" to "${p.stats.actions} · ${p.stats.marks}")
                    if (p.deadline != null) add("prazo" to short(p.deadline))
                })
                if (p.emblem) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { IconView(Icon.STAR, ink, 32.dp) }
                Label("to-dos · ${its.count { it.done }}/${its.size}")
                val room = maxOf(1, floor((info.height.value - 230) / (ROW_DP + 8)).toInt())
                if (its.isEmpty()) Empty("nenhum to-do neste projeto")
                for (t in its.sortedBy { it.done }.take(room)) AgendaRow(Entry.TodoItem(t), day) { press(6); from = p; mode = Pane.TodoOpen(t) }
                if (its.size > room) Small("+${its.size - room} to-dos")
                if (!p.emblem) AgendaRow(Entry.Add("todo"), day) { newTodo(p) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val h = Modifier.heightIn(min = 2.8.remDp)
                    Key({ busyRun { Api.deleteProject(p.id); mode = Pane.List; press(5); loadPlan() } }, Modifier.weight(1f).then(h), enabled = !busy) { KeyIcon(Icon.TRASH) }
                    if (!p.emblem) {
                        Key({ busyRun { mode = Pane.ProjectOpen(Api.setProjectActive(p.id, !p.active)); press(5); loadPlan() } }, Modifier.weight(1f).then(h), enabled = !busy) {
                            KeyIcon(if (p.active) Icon.PAUSE else Icon.PLAY)
                        }
                        Box(Modifier.weight(1f))
                        Key({
                            busyRun {
                                val ended = Api.endProject(p.id)
                                Sfx.gains()
                                mode = Pane.ProjectOpen(ended)
                                message = listOf("emblema", if (ended.outcome == "completed") "projeto completado" else "projeto finalizado")
                                press(5); loadPlan()
                            }
                        }, Modifier.weight(3f).then(h), enabled = !busy) { KeyIcon(Icon.FLAG); KeyText("emblema") }
                    }
                }
            }
            is Pane.NewProject -> {
                LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
                Field(title, { title = it }, "nome do projeto", Modifier.focusRequester(field), maxLength = 128)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val h = Modifier.heightIn(min = 2.8.remDp)
                    Key({ pickDate { deadline = it } }, Modifier.weight(1f).then(h), on = deadline.isNotEmpty()) { KeyIcon(Icon.FLAG, 16.dp) }
                    Box(Modifier.weight(2f))
                    Key({ busyRun { val said = Api.createProject(title, deadline.ifEmpty { null }); press(8); loadPlan(); mode = Pane.List; heard(said.lines) } },
                        Modifier.weight(3f).then(h), enabled = !busy && title.isNotBlank()) { KeyIcon(Icon.CHECK) }
                }
            }
            Pane.List -> {
                val items: List<Entry> = if (!plan) (day?.logs ?: emptyList()).map { Entry.Log(it) } + Entry.Day
                else buildList {
                    add(Entry.Heading("agenda · ${today?.day?.let { d -> WEEK.getOrNull(DAYS.indexOf(d)) } ?: "hoje"}"))
                    today?.items?.forEach { add(Entry.SlotItem(it)) }
                    add(Entry.Add("slot"))
                    if (schedule.isNotEmpty()) add(Entry.WeekRow(schedule.size))
                    add(Entry.Heading("to-dos")); todos.forEach { add(Entry.TodoItem(it)) }; add(Entry.Add("todo"))
                    add(Entry.Heading("projetos")); projects.forEach { add(Entry.ProjectItem(it)) }; add(Entry.Add("project"))
                }
                val perPage = maxOf(1, floor((info.height.value - 64) / (ROW_DP + 8)).toInt())
                val count = maxOf(1, ceil(items.size / perPage.toFloat()).toInt())
                if (pages != count) pages = count
                if (page >= count) page = count - 1
                if (!plan && cycle != null) CycleSteps(cycle.acted, cycle.todo, cycle.thoughts, cycle.logs, cycle.dayThought, cycle.complete)
                // the records hang on a rail: a line through every node
                Column(
                    Modifier.fillMaxWidth().then(if (!plan) Modifier.drawBehind {
                        val x = (0.7 * 18 + 5.5).dp.toPx()
                        drawLine(ink.copy(alpha = 0.35f), Offset(x, 0f), Offset(x, size.height), 1.5.dp.toPx())
                    } else Modifier),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (it in items.drop(page * perPage).take(perPage)) AgendaRow(it, day, ::openItem)
                }
            }
        }
    }
}

@Composable
private fun AgendaRow(it: Entry, day: AgendaDay?, open: (Entry) -> Unit) {
    val ink = LocalInk.current
    val sub = Type.row.copy(fontSize = 0.72.rem, color = Color.White.copy(alpha = 0.55f))
    when (it) {
        is Entry.Heading -> Label(it.text)
        is Entry.Log -> ListRow({ open(it) }, minHeight = 3.1.remDp) {
            Node(it.log.thought != null)
            Tag(clockOf(it.log.timestamp))
            if (it.log.agendaItem != null) OnTime(it.log.onTime)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(0.15.remDp)) {
                BasicText(caps(it.log.content), style = Type.row, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val thought = it.log.thought
                val said = thought?.let { t -> listOfNotNull(t.media?.title, t.content.ifEmpty { null }).joinToString(" · ") }
                BasicText(said ?: "sem thought", style = if (thought != null) sub.copy(color = ink) else sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Entry.Day -> ListRow({ open(it) }, minHeight = 3.1.remDp, dashed = day?.dayThought == null) {
            Node(day?.dayThought != null, diamond = true)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(0.15.remDp)) {
                BasicText("THOUGHT DO DIA", style = Type.row, maxLines = 1)
                BasicText(day?.dayThought?.content ?: "toque para escrever", style = if (day?.dayThought != null) sub.copy(color = ink) else sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        is Entry.TodoItem -> ListRow({ open(it) }, Modifier.alpha(if (it.todo.done) 0.55f else 1f)) {
            IconView(if (it.todo.done) Icon.CHECK else Icon.SQUARE, if (it.todo.done) ink else Color.White.copy(alpha = 0.5f), 14.dp)
            Grow(it.todo.title)
            if (it.todo.late) BasicText("ATRASO", Modifier.border(1.dp, Ink.late).padding(horizontal = 0.35.remDp, vertical = 0.1.remDp),
                style = Type.row.copy(fontSize = 0.62.rem, color = Ink.late))
            Tag(if (it.todo.done) "+${it.todo.reward}" else "${it.todo.actions.count { a -> a.acted }}/${it.todo.actions.size}")
        }
        is Entry.ProjectItem -> ListRow({ open(it) }, Modifier.alpha(if (!it.project.active && !it.project.emblem) 0.55f else 1f)) {
            IconView(if (it.project.emblem) Icon.STAR else if (it.project.active) Icon.PLAY else Icon.PAUSE, ink, 14.dp)
            Grow(it.project.name)
            Tag("${it.project.stats.todosDone}/${it.project.stats.todos}")
        }
        is Entry.SlotItem -> {
            val s = it.item
            // what is past and empty fades; what is open now is lit
            ListRow({ open(it) }, Modifier.alpha(if (s.state == "missed") 0.45f else 1f).testTag("slot")) {
                when {
                    s.state == "done" && s.onTime -> OnTime(true)
                    s.state == "done" -> IconView(Icon.CHECK, ink, 14.dp)
                    s.state == "now" -> IconView(Icon.PLAY, ink, 14.dp)
                    else -> IconView(Icon.CIRCLE, Color.White.copy(alpha = 0.5f), 14.dp)
                }
                Grow(slotName(s))
                if (s.state == "now") Tag("agora")
                Tag(span(s).ifEmpty { "dia" })
            }
        }
        is Entry.WeekRow -> ListRow({ open(it) }) {
            IconView(Icon.CALENDAR, ink, 14.dp)
            Grow(caps("semana"))
            Tag("${it.count}")
        }
        is Entry.Add -> ListRow({ open(it) }, dashed = true) {
            IconView(Icon.PLUS, ink, 14.dp)
            Grow(caps(when (it.what) { "slot" -> "horário"; "todo" -> "to-do"; else -> "projeto" }), Type.row.copy(color = ink))
        }
    }
}

/** A record's node on the rail: lit where a thought is. */
@Composable
private fun Node(on: Boolean, diamond: Boolean = false) {
    val ink = LocalInk.current
    val shape = if (diamond) androidx.compose.ui.graphics.RectangleShape else androidx.compose.foundation.shape.CircleShape
    Box(
        Modifier.size(11.dp).then(if (diamond) Modifier.rotate(45f) else Modifier)
            .background(if (on) ink else Color.Black, shape).border(1.5.dp, ink, shape),
    )
}

/** The four steps of the cycle, linked; the to-do the one that may be skipped. */
@Composable
private fun CycleSteps(acted: Boolean, todo: Boolean, thoughts: Int, logs: Int, dayThought: Boolean, complete: Boolean) {
    val ink = LocalInk.current
    val steps = listOf(
        Triple("agir", acted, false),
        Triple("to-do", todo, true),
        Triple("$thoughts/$logs", logs > 0 && thoughts == logs, false),
        Triple("dia", dayThought, false),
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        steps.forEachIndexed { i, (label, done, optional) ->
            if (i > 0) Box(Modifier.weight(1f).height(1.5.dp).background(ink.copy(alpha = if (done) 1f else 0.25f)))
            val box = Modifier.alpha(if (done) 1f else 0.45f).background(if (done) ink.copy(alpha = 0.2f) else Color.Transparent)
            BasicText(
                caps(label),
                (if (optional) box.dashed(ink) else box.border(1.5.dp, ink))
                    .padding(horizontal = 0.45.remDp, vertical = 0.25.remDp),
                style = Type.row.copy(fontSize = 0.66.rem, color = if (complete) Color.White else ink),
            )
        }
    }
}
