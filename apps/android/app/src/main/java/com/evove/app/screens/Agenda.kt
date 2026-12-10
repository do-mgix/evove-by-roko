package com.evove.app.screens

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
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
import com.evove.app.api.CycleItem
import com.evove.app.api.DayLog
import com.evove.app.api.JournalDoc
import com.evove.app.api.JournalDocMeta
import com.evove.app.api.MediaItem
import com.evove.app.api.MediaTag
import com.evove.app.api.Project
import com.evove.app.api.Todo
import com.evove.app.api.TokenArchiveDay
import com.evove.app.api.TokenDay
import com.evove.app.api.TokenHistoryResponse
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.ceil
import kotlin.math.floor

// The Agenda, redesigned around Evove's interface rule: big icon buttons for
// navigation, zero scroll everywhere, and simple paginated lists per section.
//
// Opens on a 2x4 grid of big icon tiles covering everything in ~/journal:
//   1. HORÁRIOS  — today's slots (vv / v / agora), FOLGA mode, full week
//   2. DIÁRIO    — day's records + thoughts rail + journal text reader
//   3. LUAS      — lunar cycles (NOVA AGENDA requires real agenda edit)
//   4. TOKENS    — daily token ledger (live Evove + imported token-history)
//   5. TO-DOS    — deadlines, special-agenda tasks, linked actions
//   6. PROJETOS  — active/paused projects & emblems
//   7. MÍDIAS    — titles & 3-day patch promotion
//   8. ARQUIVO   — all ~/journal records converted to JSON in the DB

private const val ROW_DP = 50
private const val PICK = 6
private const val CHIPS = 4

private val KIND_LABEL = linkedMapOf("serie" to "série", "filme" to "filme", "jogo" to "jogo", "leitura" to "leitura", "musica" to "música", "video" to "vídeo")
private val STATUSES = listOf("ativo", "fila", "finalizado", "retirado", "morto")
private val WEEK = listOf("seg", "ter", "qua", "qui", "sex", "sáb", "dom")
private val DAYS = listOf("SEG", "TER", "QUA", "QUI", "SEX", "SAB", "DOM")
private val WEEK_FILTERS = listOf<String?>(null, "*", "SEG", "TER", "QUA", "QUI", "SEX", "SAB", "DOM", "FOLGA")
// Special non-action group labels from ~/journal/agenda that can be scheduled directly
private val GROUP_SLOTS = listOf("TREINO", "ENTRETENIMENTO")

private sealed interface Pane {
    data object Hub : Pane
    data object Schedule : Pane
    data object Week : Pane
    data object NewSlot : Pane
    data class SlotOpen(val item: AgendaItem, val fromWeek: Boolean = false) : Pane
    data object Records : Pane
    data class Thought(val log: DayLog?) : Pane
    data class PickTitle(val log: DayLog, val kind: String) : Pane
    data class Journal(val journal: com.evove.app.api.Journal) : Pane
    data object Cycles : Pane
    data class CycleOpen(val item: CycleItem) : Pane
    data object NewCycle : Pane
    data object Tokens : Pane
    data class TokenDayOpen(val live: TokenDay? = null, val archive: TokenArchiveDay? = null) : Pane
    data object Todos : Pane
    data class TodoOpen(val todo: Todo) : Pane
    data object NewTodo : Pane
    data object Projects : Pane
    data class ProjectOpen(val project: Project) : Pane
    data object NewProject : Pane
    data object Titles : Pane
    data class TitleOpen(val item: MediaItem) : Pane
    data object Archive : Pane
    data class DocOpen(val doc: JournalDoc) : Pane
    data class DocEntryOpen(val doc: JournalDoc, val index: Int, val item: JsonObject) : Pane
    data class NewDocEntry(val doc: JournalDoc) : Pane
}

private fun clock(hhmm: String?): String {
    val d = hhmm?.filter { it.isDigit() } ?: return ""
    if (d.length !in 3..4) return ""
    val p = d.padStart(4, '0')
    return p.take(2) + ":" + p.drop(2)
}

private fun span(it: AgendaItem): String = listOf(clock(it.start), clock(it.end)).filter { t -> t.isNotEmpty() }.joinToString("–")

private fun daysOf(it: AgendaItem): String = when {
    it.date != null -> short(it.date)
    it.day == "FOLGA" -> "folga"
    it.day == "*" || it.day == null -> "todo dia"
    else -> WEEK.getOrNull(DAYS.indexOf(it.day)) ?: it.day.lowercase()
}

private fun slotName(it: AgendaItem): String = it.actionName ?: it.label

fun dateLabel(iso: String?): String {
    val d = runCatching { LocalDate.parse(iso) }.getOrNull() ?: return ""
    return "${WEEK[d.dayOfWeek.value - 1]} ${d.dayOfMonth.toString().padStart(2, '0')}/${d.monthValue.toString().padStart(2, '0')}"
}

fun short(iso: String?): String = if (iso == null || iso.length < 10) "" else iso.substring(8, 10) + "/" + iso.substring(5, 7)

private fun hours(seconds: Long): String = when {
    seconds < 3600 -> "${seconds / 60}min"
    seconds < 86400 -> "${seconds / 3600}h"
    else -> "${seconds / 86400}d ${(seconds % 86400) / 3600}h"
}

@Composable
fun AgendaScreen(onHome: () -> Unit, onCalendar: () -> Unit, onLogs: (LogsAt) -> Unit) {
    var mode by remember { mutableStateOf<Pane>(Pane.Hub) }
    var offset by remember { mutableIntStateOf(0) }
    var day by remember { mutableStateOf<AgendaDay?>(null) }
    var todos by remember { mutableStateOf<List<Todo>>(emptyList()) }
    var projects by remember { mutableStateOf<List<Project>>(emptyList()) }
    var actions by remember { mutableStateOf<List<Action>>(emptyList()) }
    var today by remember { mutableStateOf<AgendaToday?>(null) }
    var schedule by remember { mutableStateOf<List<AgendaItem>>(emptyList()) }
    var cycles by remember { mutableStateOf<List<CycleItem>>(emptyList()) }
    var tokenHist by remember { mutableStateOf<TokenHistoryResponse?>(null) }
    var docs by remember { mutableStateOf<List<JournalDocMeta>>(emptyList()) }
    var allTitles by remember { mutableStateOf<List<MediaItem>>(emptyList()) }

    var weekFilter by remember { mutableStateOf<String?>(null) }
    var docCategory by remember { mutableStateOf<String?>(null) }
    var tokensArchive by remember { mutableStateOf(false) }
    var journalLogs by remember { mutableStateOf(false) }

    // slot creation
    var slotAction by remember { mutableStateOf<Action?>(null) }
    var slotGroup by remember { mutableStateOf<String?>(null) }
    var slotStart by remember { mutableStateOf("") }
    var slotEnd by remember { mutableStateOf("") }
    var slotDays by remember { mutableStateOf<Set<String>>(emptySet()) }

    // cycle creation
    var cycleTitle by remember { mutableStateOf("") }
    var cycleMoons by remember { mutableIntStateOf(2) }
    var cycleKind by remember { mutableStateOf("agenda") }
    var cycleDue by remember { mutableStateOf("") }

    // thought / titles / todo / project / doc entry forms
    var draft by remember { mutableStateOf("") }
    var tag by remember { mutableStateOf<MediaTag?>(null) }
    var titles by remember { mutableStateOf<Map<String, List<MediaItem>>>(emptyMap()) }
    var query by remember { mutableStateOf("") }
    var titleKind by remember { mutableStateOf<String?>(null) }
    var title by remember { mutableStateOf("") }
    var bodyDraft by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf<List<String>>(emptyList()) }
    var deadline by remember { mutableStateOf("") }
    var projectId by remember { mutableStateOf<String?>(null) }
    var pickPage by remember { mutableIntStateOf(0) }
    var from by remember { mutableStateOf<Project?>(null) }

    var message by remember { mutableStateOf<List<String>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(0) }
    var pages by remember { mutableIntStateOf(1) }

    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val field = remember { FocusRequester() }

    suspend fun loadDay() {
        try { day = Api.agendaDay(offset) } catch (e: Exception) { message = listOf(e.message ?: "erro") }
    }
    suspend fun loadSchedule() {
        try {
            val a = scope.async { Api.agendaToday() }
            val w = scope.async { Api.agendaItems() }
            today = a.await(); schedule = w.await()
        } catch (e: Exception) { message = listOf(e.message ?: "erro") }
    }
    suspend fun loadPlan() {
        try {
            val a = scope.async { Api.agendaToday() }
            val w = scope.async { Api.agendaItems() }
            val t = scope.async { Api.todos() }
            val p = scope.async { Api.projects() }
            val c = scope.async { runCatching { Api.cycles().items }.getOrDefault(emptyList()) }
            val d = scope.async { runCatching { Api.journalDocs().items }.getOrDefault(emptyList()) }
            val m = scope.async { runCatching { Api.media(titleKind).items }.getOrDefault(emptyList()) }
            today = a.await(); schedule = w.await(); todos = t.await(); projects = p.await()
            cycles = c.await(); docs = d.await(); allTitles = m.await()
        } catch (e: Exception) { message = listOf(e.message ?: "erro") }
    }
    suspend fun loadTitles(kind: String) {
        try { titles = titles + (kind to Api.media(kind).items) } catch (e: Exception) { message = listOf(e.message ?: "erro") }
    }
    suspend fun loadAllTitles() {
        try { allTitles = Api.media(titleKind).items } catch (e: Exception) { message = listOf(e.message ?: "erro") }
    }
    suspend fun loadTokens() {
        try { tokenHist = Api.tokenHistory() } catch (e: Exception) { message = listOf(e.message ?: "erro") }
    }
    suspend fun loadCycles() {
        try { cycles = Api.cycles().items } catch (e: Exception) { message = listOf(e.message ?: "erro") }
    }
    suspend fun loadDocs() {
        try { docs = Api.journalDocs().items } catch (e: Exception) { message = listOf(e.message ?: "erro") }
    }

    LaunchedEffect(Unit) {
        val a = scope.async { loadDay() }
        val b = scope.async { loadPlan() }
        val c = scope.async { runCatching { tokenHist = Api.tokenHistory() } }
        a.await(); b.await(); c.await()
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
    fun go(next: Pane) { page = 0; message = emptyList(); mode = next; Sfx.powerOn() }
    fun fail(e: Exception) { message = listOf(e.message ?: "erro") }
    fun heard(lines: List<com.evove.app.api.Line>) {
        if (lines.isEmpty()) return
        message = lines.map { it.text }
        Evove.refresh()
    }
    fun busyRun(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() } catch (e: Exception) { fail(e) } finally { busy = false }
        }
    }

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

    fun newSlot() {
        press(6)
        slotAction = null; slotGroup = null; slotStart = ""; slotEnd = ""; slotDays = emptySet(); pickPage = 0
        mode = Pane.NewSlot
        if (actions.isEmpty()) scope.launch { actions = runCatching { Api.actions() }.getOrDefault(emptyList()) }
    }

    fun newTodo(project: Project?) {
        press(6)
        deadline = ""; title = ""; chosen = emptyList(); projectId = project?.id; pickPage = 0
        from = project
        mode = Pane.NewTodo
        if (actions.isEmpty()) scope.launch { actions = runCatching { Api.actions() }.getOrDefault(emptyList()) }
    }

    fun back() {
        message = emptyList()
        page = 0
        mode = when (val cur = mode) {
            Pane.Hub -> Pane.Hub
            Pane.Schedule, Pane.Records, Pane.Cycles, Pane.Tokens, Pane.Todos, Pane.Projects, Pane.Titles, Pane.Archive -> Pane.Hub
            Pane.Week, Pane.NewSlot -> Pane.Schedule
            is Pane.SlotOpen -> if (cur.fromWeek) Pane.Week else Pane.Schedule
            is Pane.Thought, is Pane.Journal -> Pane.Records
            is Pane.PickTitle -> Pane.Thought(cur.log)
            is Pane.CycleOpen, Pane.NewCycle -> { scope.launch { loadCycles() }; Pane.Cycles }
            is Pane.TokenDayOpen -> Pane.Tokens
            is Pane.TodoOpen, Pane.NewTodo -> {
                val p = from
                if (p != null) Pane.ProjectOpen(projects.find { it.id == p.id } ?: p) else { from = null; Pane.Todos }
            }
            is Pane.ProjectOpen, Pane.NewProject -> { from = null; Pane.Projects }
            is Pane.TitleOpen -> { scope.launch { loadAllTitles() }; Pane.Titles }
            is Pane.DocOpen -> { scope.launch { loadDocs() }; Pane.Archive }
            is Pane.DocEntryOpen -> Pane.DocOpen(cur.doc)
            is Pane.NewDocEntry -> Pane.DocOpen(cur.doc)
        }
    }

    BackHandler(enabled = mode != Pane.Hub) { back() }

    val m = mode
    val cycle = day?.cycle
    val dueCycles = cycles.count { it.overdue }
    DarkScreen(
        Ink.agenda, display = 0.15f,
        displayContent = {
            when {
                message.isNotEmpty() -> Message(message)
                m == Pane.Hub -> {
                    Big("agenda")
                    val slots = today?.items.orEmpty()
                    Small(buildString {
                        append(if (today?.dayOff == true) "folga" else today?.day?.lowercase() ?: "hoje")
                        append(" · ${slots.count { it.state == "done" }}/${slots.size} horários")
                        if (dueCycles > 0) append(" · $dueCycles ${if (dueCycles == 1) "lua" else "luas"}")
                    })
                }
                m == Pane.Schedule -> {
                    val td = today
                    Big(if (td?.dayOff == true) "folga" else "horários · ${td?.day?.let { d -> WEEK.getOrNull(DAYS.indexOf(d)) } ?: "hoje"}")
                    val slots = td?.items.orEmpty()
                    val vvs = slots.count { it.state == "done" && it.onTime }
                    val vs = slots.count { it.state == "done" && !it.onTime }
                    Small("${slots.count { it.state == "done" }}/${slots.size} feitos · $vvs vv · $vs v")
                }
                m == Pane.Week -> {
                    val lbl = when (weekFilter) {
                        null -> "todos"
                        "*" -> "todo dia"
                        "FOLGA" -> "folga"
                        else -> WEEK.getOrNull(DAYS.indexOf(weekFilter)) ?: weekFilter!!
                    }
                    Big("semana · $lbl")
                    Small("${schedule.size} horários · vv +${today?.tokensOnTime ?: 2}t · v +${today?.tokensDay ?: 1}t")
                }
                m == Pane.NewSlot -> {
                    Big(slotAction?.name ?: slotGroup ?: "novo horário")
                    Small(listOf(
                        if (slotStart.isEmpty()) "início?" else clock(slotStart) + (if (slotEnd.isEmpty()) "" else "–" + clock(slotEnd)),
                        when {
                            "FOLGA" in slotDays -> "folga"
                            slotDays.isEmpty() || slotDays.size == 7 -> "todo dia"
                            else -> DAYS.filter { it in slotDays }.joinToString(" ") { WEEK[DAYS.indexOf(it)] }
                        },
                    ).joinToString(" · "))
                }
                m is Pane.SlotOpen -> {
                    Big(slotName(m.item))
                    Small("${span(m.item).ifEmpty { "sem horário" }} · ${daysOf(m.item)}")
                }
                m == Pane.Records -> {
                    Big(if (offset == 0) "hoje" else dateLabel(day?.date))
                    if (cycle != null) Small(if (cycle.complete) "ciclo completo" else "${cycle.thoughts}/${cycle.logs} thoughts · ${if (cycle.dayThought) "dia escrito" else "dia aberto"}")
                }
                m is Pane.Thought -> {
                    Big(m.log?.content ?: "thought do dia")
                    Small(tag?.let { "sobre ${it.title}" } ?: if (m.log != null) "o que você pensa disso?" else "feche o ciclo do dia")
                }
                m is Pane.PickTitle -> { Big(KIND_LABEL[m.kind] ?: m.kind); Small("escolha o título, ou crie um") }
                m is Pane.Journal -> { Big("journal"); Small("${dateLabel(day?.date)} · ${if (journalLogs) "logs" else "thoughts"}") }
                m == Pane.Cycles -> {
                    Big("luas")
                    Small("${cycles.size} ciclos · ${if (dueCycles > 0) "$dueCycles vencido${if (dueCycles > 1) "s" else ""}" else "em dia"}")
                }
                m is Pane.CycleOpen -> {
                    Big(m.item.title)
                    Small("${m.item.moons} ${if (m.item.moons == 1) "lua" else "luas"} · ${short(m.item.dueDate)}")
                }
                m == Pane.NewCycle -> {
                    Big("novo ciclo")
                    Small("${cycleMoons}L · $cycleKind" + if (cycleDue.isNotEmpty()) " · ${short(cycleDue)}" else "")
                }
                m == Pane.Tokens -> {
                    Big("tokens")
                    Small("saldo ${tokenHist?.balance ?: 0}/${tokenHist?.maxTokens ?: 25}t · ${if (tokensArchive) "histórico" else "evove"}")
                }
                m is Pane.TokenDayOpen -> {
                    val d = m.live?.date?.let(::dateLabel) ?: m.archive?.date?.let(::dateLabel) ?: m.archive?.dateRaw ?: "dia"
                    Big(d)
                    val sub = m.live?.let { "+${it.gained}t · −${it.spent}t · saldo ${if (it.net >= 0) "+" else ""}${it.net}t" }
                        ?: m.archive?.balances?.joinToString(" · ") { "${it.value}${it.unit}" }.orEmpty()
                    if (sub.isNotEmpty()) Small(sub)
                }
                m == Pane.Todos -> {
                    Big("to-dos")
                    Small("${todos.count { !it.done }} abertos · ${todos.count { it.late && !it.done }} atrasados")
                }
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
                m == Pane.NewTodo -> {
                    Big("novo to-do")
                    val pn = projects.find { it.id == projectId }?.name
                    Small("${chosen.size} ${if (chosen.size == 1) "ação" else "ações"}" + (pn?.let { " · $it" } ?: "") + (if (deadline.isNotEmpty()) " · até ${short(deadline)}" else ""))
                }
                m == Pane.Projects -> {
                    Big("projetos")
                    Small("${projects.count { !it.emblem && it.active }} ativos · ${projects.count { it.emblem }} emblemas")
                }
                m is Pane.ProjectOpen -> {
                    val p = m.project
                    Big(p.name)
                    Small((if (p.emblem) (if (p.outcome == "completed") "emblema · completado" else "emblema · finalizado") else if (p.active) "ativo" else "desativado") +
                        " · ${p.stats.todosDone}/${p.stats.todos} to-dos")
                }
                m == Pane.NewProject -> { Big("novo projeto"); if (deadline.isNotEmpty()) Small("até ${short(deadline)}") }
                m == Pane.Titles -> {
                    Big("mídias")
                    Small("${titleKind?.let { KIND_LABEL[it] } ?: "todos"} · ${allTitles.count { it.status == "ativo" }} ativos · ${allTitles.size} total")
                }
                m is Pane.TitleOpen -> {
                    val t = m.item
                    Big(t.title)
                    Small("${KIND_LABEL[t.kind] ?: t.kind} · ${t.status}" + (t.note?.let { " · $it" } ?: ""))
                }
                m == Pane.Archive -> {
                    Big("journal")
                    Small("${docs.size} registros json · ${docCategory ?: "todos"}")
                }
                m is Pane.DocOpen -> {
                    Big(m.doc.title)
                    Small("${m.doc.itemCount} ${if (m.doc.itemCount == 1) "item" else "itens"} · ${m.doc.category}")
                }
                m is Pane.DocEntryOpen -> {
                    val k = m.doc.payload["kind"]?.toString()?.trim('"') ?: m.doc.docKey
                    Big(docItemTitle(k, m.item))
                    Small(m.doc.title)
                }
                m is Pane.NewDocEntry -> {
                    Big("novo item")
                    Small(m.doc.title)
                }
            }
        },
        bar = {
            fun nextPage() { press(2); page = (page + 1) % maxOf(1, pages); Sfx.powerOn() }
            when (m) {
                Pane.Hub -> {
                    Key({ press(1); onCalendar() }, Modifier.at(1).testTag("calendar")) { KeyIcon(Icon.CALENDAR) }
                    Key({ press(4); go(Pane.Schedule); scope.launch { loadSchedule() } }, Modifier.at(2).testTag("plan")) { KeyIcon(Icon.CLOCK) }
                    Key({ press(4); go(Pane.Records); scope.launch { loadDay() } }, Modifier.at(3).testTag("records")) { KeyIcon(Icon.LIST) }
                    Key({ press(4); go(Pane.Cycles); scope.launch { loadCycles() } }, Modifier.at(4).testTag("cycles")) { KeyIcon(Icon.MOON) }
                    Key({ press(5); go(Pane.Archive); scope.launch { loadDocs() } }, Modifier.at(5).testTag("archive")) { KeyIcon(Icon.BOOK) }
                }
                Pane.Schedule -> {
                    Key({ press(0); back() }, Modifier.at(1)) { KeyIcon(Icon.LEFT) }
                    Key({
                        busyRun {
                            val r = Api.toggleDayOff()
                            press(5); loadSchedule()
                            message = listOf(if (r.dayOff) "modo folga" else "agenda normal")
                        }
                    }, Modifier.at(2).testTag("day-off"), on = today?.dayOff == true) { KeyIcon(Icon.SUN) }
                    Key(::nextPage, Modifier.at(3), enabled = pages > 1) { KeyIcon(Icon.DOWN) }
                    Key({ press(5); weekFilter = null; go(Pane.Week) }, Modifier.at(4).testTag("week")) { KeyIcon(Icon.CALENDAR) }
                    Key({ newSlot() }, Modifier.at(5).testTag("new-slot")) { KeyIcon(Icon.PLUS) }
                }
                Pane.Week -> {
                    Key({ press(0); back() }, Modifier.at(1)) { KeyIcon(Icon.LEFT) }
                    if (pages > 1) Ticks(pages, page, Modifier.at(2)) else Box(Modifier.at(2))
                    Key(::nextPage, Modifier.at(3), enabled = pages > 1) { KeyIcon(Icon.DOWN) }
                    Key({
                        press(4)
                        weekFilter = WEEK_FILTERS[(WEEK_FILTERS.indexOf(weekFilter) + 1) % WEEK_FILTERS.size]
                        page = 0
                    }, Modifier.at(4).testTag("week-filter")) { KeyIcon(Icon.SHUFFLE) }
                    Key({ newSlot() }, Modifier.at(5)) { KeyIcon(Icon.PLUS) }
                }
                Pane.Records -> {
                    Key({ press(0); back() }, Modifier.at(1)) { KeyIcon(Icon.LEFT) }
                    Key({ press(1); offset -= 1; page = 0; scope.launch { loadDay() } }, Modifier.at(2)) { KeyIcon(Icon.UP) }
                    Key(::nextPage, Modifier.at(3), enabled = pages > 1) { KeyIcon(Icon.DOWN) }
                    Key({
                        val d = day ?: return@Key
                        press(5)
                        scope.launch {
                            try { page = 0; mode = Pane.Journal(Api.journal(d.date)) } catch (e: Exception) { fail(e) }
                        }
                    }, Modifier.at(4).testTag("journal")) { KeyIcon(Icon.BOOK) }
                    Key({
                        if (offset < 0) { press(3); offset = minOf(0, offset + 1); page = 0; scope.launch { loadDay() } }
                        else { press(4); go(Pane.Schedule); scope.launch { loadSchedule() } }
                    }, Modifier.at(5)) { KeyIcon(if (offset < 0) Icon.RIGHT else Icon.CLOCK) }
                }
                is Pane.Journal -> {
                    Key({ press(0); back() }, Modifier.at(1, 2)) { KeyIcon(Icon.LEFT) }
                    if (pages > 1) Ticks(pages, page, Modifier.at(3)) else Box(Modifier.at(3))
                    Key(::nextPage, Modifier.at(4), enabled = pages > 1) { KeyIcon(Icon.DOWN) }
                }
                Pane.Cycles -> {
                    Key({ press(0); back() }, Modifier.at(1)) { KeyIcon(Icon.LEFT) }
                    if (pages > 1) Ticks(pages, page, Modifier.at(2)) else Box(Modifier.at(2))
                    Key(::nextPage, Modifier.at(3), enabled = pages > 1) { KeyIcon(Icon.DOWN) }
                    Key({ press(6); cycleTitle = ""; cycleMoons = 2; cycleKind = "agenda"; cycleDue = ""; go(Pane.NewCycle) }, Modifier.at(5).testTag("new-cycle")) { KeyIcon(Icon.PLUS) }
                }
                Pane.Tokens, is Pane.TokenDayOpen -> {
                    Key({ press(0); back() }, Modifier.at(1, 2)) { KeyIcon(Icon.LEFT) }
                    if (pages > 1) Ticks(pages, page, Modifier.at(3)) else Box(Modifier.at(3))
                    Key(::nextPage, Modifier.at(4), enabled = pages > 1) { KeyIcon(Icon.DOWN) }
                }
                Pane.Todos -> {
                    Key({ press(0); back() }, Modifier.at(1)) { KeyIcon(Icon.LEFT) }
                    if (pages > 1) Ticks(pages, page, Modifier.at(2)) else Box(Modifier.at(2))
                    Key(::nextPage, Modifier.at(3), enabled = pages > 1) { KeyIcon(Icon.DOWN) }
                    Key({ newTodo(null) }, Modifier.at(5).testTag("new-todo")) { KeyIcon(Icon.PLUS) }
                }
                Pane.Projects -> {
                    Key({ press(0); back() }, Modifier.at(1)) { KeyIcon(Icon.LEFT) }
                    if (pages > 1) Ticks(pages, page, Modifier.at(2)) else Box(Modifier.at(2))
                    Key(::nextPage, Modifier.at(3), enabled = pages > 1) { KeyIcon(Icon.DOWN) }
                    Key({ press(6); deadline = ""; title = ""; go(Pane.NewProject) }, Modifier.at(5).testTag("new-project")) { KeyIcon(Icon.PLUS) }
                }
                Pane.Titles -> {
                    Key({ press(0); back() }, Modifier.at(1)) { KeyIcon(Icon.LEFT) }
                    if (pages > 1) Ticks(pages, page, Modifier.at(2)) else Box(Modifier.at(2))
                    Key(::nextPage, Modifier.at(3), enabled = pages > 1) { KeyIcon(Icon.DOWN) }
                    Key({
                        press(4)
                        val keys = listOf<String?>(null) + KIND_LABEL.keys
                        titleKind = keys[(keys.indexOf(titleKind) + 1) % keys.size]
                        page = 0
                        scope.launch { loadAllTitles() }
                    }, Modifier.at(4, 2).testTag("titles-filter")) { KeyText(titleKind?.let { KIND_LABEL[it] } ?: "todos", Type.key.copy(fontSize = 0.68.rem)) }
                }
                Pane.Archive -> {
                    Key({ press(0); back() }, Modifier.at(1, 2)) { KeyIcon(Icon.LEFT) }
                    if (pages > 1) Ticks(pages, page, Modifier.at(3)) else Box(Modifier.at(3))
                    Key(::nextPage, Modifier.at(4), enabled = pages > 1) { KeyIcon(Icon.DOWN) }
                }
                is Pane.DocOpen -> {
                    Key({ press(0); back() }, Modifier.at(1)) { KeyIcon(Icon.LEFT) }
                    if (pages > 1) Ticks(pages, page, Modifier.at(2)) else Box(Modifier.at(2))
                    Key(::nextPage, Modifier.at(3), enabled = pages > 1) { KeyIcon(Icon.DOWN) }
                    if (m.doc.docKey in EDITABLE_DOCS) {
                        Key({ press(6); title = ""; bodyDraft = ""; go(Pane.NewDocEntry(m.doc)) }, Modifier.at(5).testTag("new-doc-item")) { KeyIcon(Icon.PLUS) }
                    }
                }
                is Pane.DocEntryOpen -> {
                    Key({ press(0); back() }, Modifier.at(1, 2)) { KeyIcon(Icon.LEFT) }
                    if (pages > 1) Ticks(pages, page, Modifier.at(3)) else Box(Modifier.at(3))
                    Key(::nextPage, Modifier.at(4), enabled = pages > 1) { KeyIcon(Icon.DOWN) }
                }
                else -> {
                    Key({ press(0); back() }, Modifier.at(1, 2)) { KeyIcon(Icon.LEFT) }
                }
            }
            HomeKey { press(0); onHome() }
        },
    ) { info ->
        val ink = LocalInk.current
        when (m) {
            Pane.Hub -> {
                val slots = today?.items.orEmpty()
                val doneSlots = slots.count { it.state == "done" }
                val recSub = if (cycle != null) "${cycle.thoughts}/${cycle.logs}" else "hoje"
                val openTodos = todos.count { !it.done }
                val activeProjects = projects.count { !it.emblem && it.active }
                val activeTitles = allTitles.count { it.status == "ativo" }
                Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HubKey(Icon.CLOCK, "horários", if (today?.dayOff == true) "folga · $doneSlots/${slots.size}" else "$doneSlots/${slots.size}",
                            tag = "hub-schedule", modifier = Modifier.weight(1f).fillMaxHeight()) {
                            press(4); go(Pane.Schedule); scope.launch { loadSchedule() }
                        }
                        HubKey(Icon.LIST, "diário", recSub,
                            tag = "hub-records", modifier = Modifier.weight(1f).fillMaxHeight()) {
                            press(4); go(Pane.Records); scope.launch { loadDay() }
                        }
                    }
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HubKey(Icon.MOON, "luas", if (dueCycles > 0) "$dueCycles venc." else "${cycles.size} ciclos",
                            alert = dueCycles > 0, tag = "hub-cycles", modifier = Modifier.weight(1f).fillMaxHeight()) {
                            press(4); go(Pane.Cycles); scope.launch { loadCycles() }
                        }
                        HubKey(Icon.COIN, "tokens", "${tokenHist?.balance ?: 0}t",
                            tag = "hub-tokens", modifier = Modifier.weight(1f).fillMaxHeight()) {
                            press(4); go(Pane.Tokens); scope.launch { loadTokens() }
                        }
                    }
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HubKey(Icon.TASK, "to-dos", "$openTodos abertos",
                            tag = "hub-todos", modifier = Modifier.weight(1f).fillMaxHeight()) {
                            press(4); go(Pane.Todos)
                        }
                        HubKey(Icon.FLAG, "projetos", "$activeProjects ativos",
                            tag = "hub-projects", modifier = Modifier.weight(1f).fillMaxHeight()) {
                            press(4); go(Pane.Projects)
                        }
                    }
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HubKey(Icon.EYE, "mídias", "$activeTitles ativos",
                            tag = "hub-titles", modifier = Modifier.weight(1f).fillMaxHeight()) {
                            press(4); go(Pane.Titles); scope.launch { loadAllTitles() }
                        }
                        HubKey(Icon.BOOK, "arquivo", "${docs.size} json",
                            tag = "hub-archive", modifier = Modifier.weight(1f).fillMaxHeight()) {
                            press(4); go(Pane.Archive); scope.launch { loadDocs() }
                        }
                    }
                }
            }
            Pane.Schedule -> {
                val list = today?.items.orEmpty()
                val perPage = maxOf(1, floor((info.height.value - 20) / (ROW_DP + 8)).toInt())
                val count = maxOf(1, ceil(list.size / perPage.toFloat()).toInt())
                if (pages != count) pages = count
                if (page >= count) page = count - 1
                if (list.isEmpty()) Empty("nenhum horário hoje · toque + para criar")
                for (s in list.drop(page * perPage).take(perPage)) {
                    ListRow({ press(6); mode = Pane.SlotOpen(s) }, Modifier.alpha(if (s.state == "missed") 0.45f else 1f).testTag("slot")) {
                        when {
                            s.state == "done" && s.onTime -> OnTime(true)
                            s.state == "done" -> OnTime(false)
                            s.state == "now" -> IconView(Icon.PLAY, ink, 14.dp)
                            else -> IconView(Icon.CIRCLE, Color.White.copy(alpha = 0.5f), 14.dp)
                        }
                        Grow(slotName(s))
                        if (s.state == "now") Tag("agora")
                        Tag(span(s).ifEmpty { "dia" })
                    }
                }
            }
            Pane.Week -> {
                val all = schedule
                    .filter { weekFilter == null || (it.date == null && it.day == weekFilter) }
                    .sortedWith(compareBy({ it.date ?: "" }, { if (it.day == "*") -1 else if (it.day == "FOLGA") 99 else DAYS.indexOf(it.day) }, { clock(it.start) }))
                val perPage = maxOf(1, floor((info.height.value - 20) / (ROW_DP + 8)).toInt())
                val count = maxOf(1, ceil(all.size / perPage.toFloat()).toInt())
                if (pages != count) pages = count
                if (page >= count) page = count - 1
                if (all.isEmpty()) Empty("nenhum horário neste filtro")
                for (t in all.drop(page * perPage).take(perPage)) {
                    ListRow({ press(6); mode = Pane.SlotOpen(today?.items?.find { it.id == t.id } ?: t, fromWeek = true) }) {
                        Tag(daysOf(t))
                        Grow(slotName(t))
                        if (span(t).isNotEmpty()) Tag(span(t))
                    }
                }
            }
            Pane.NewSlot -> {
                val pickPages = maxOf(1, ceil(actions.size / PICK.toFloat()).toInt())
                Label("ação · ${pickPage + 1}/$pickPages")
                for (pair in actions.drop(pickPage * PICK).take(PICK).chunked(2)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (a in pair) {
                            Key({ press(7); slotGroup = null; slotAction = if (slotAction?.id == a.id) null else a },
                                Modifier.weight(1f).heightIn(min = 2.4.remDp), on = slotAction?.id == a.id) {
                                KeyText(a.name, Type.key.copy(fontSize = 0.66.rem))
                            }
                        }
                        if (pair.size == 1) Box(Modifier.weight(1f))
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (g in GROUP_SLOTS) {
                        Key({ press(7); slotAction = null; slotGroup = if (slotGroup == g) null else g },
                            Modifier.weight(1f).heightIn(min = 2.2.remDp), on = slotGroup == g, ghost = slotGroup != g) {
                            KeyText(g, Type.key.copy(fontSize = 0.64.rem))
                        }
                    }
                }
                Label("dias · nenhum = todo dia")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    DAYS.forEachIndexed { i, d ->
                        Key({ press(7); slotDays = (slotDays - "FOLGA").let { if (d in it) it - d else it + d } },
                            Modifier.weight(1f).heightIn(min = 2.2.remDp), on = d in slotDays) {
                            KeyText(WEEK[i].take(3), Type.key.copy(fontSize = 0.56.rem))
                        }
                    }
                    Key({ press(7); slotDays = if ("FOLGA" in slotDays) emptySet() else setOf("FOLGA") },
                        Modifier.weight(1.3f).heightIn(min = 2.2.remDp), on = "FOLGA" in slotDays) {
                        KeyText("flg", Type.key.copy(fontSize = 0.56.rem))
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
                    val ready = (slotAction != null || slotGroup != null) && slotStart.isNotEmpty()
                    Key({
                        val label = slotAction?.name ?: slotGroup ?: return@Key
                        val actionId = slotAction?.id
                        busyRun {
                            val days = when {
                                "FOLGA" in slotDays -> listOf("FOLGA")
                                slotDays.isEmpty() || slotDays.size == 7 -> listOf("*")
                                else -> DAYS.filter { it in slotDays }
                            }
                            for (d in days) Api.createSlot(slotStart, slotEnd, d, actionId, label)
                            press(8); loadSchedule(); loadCycles()
                            mode = Pane.Schedule
                            message = listOf(label, "salvo na agenda · ${clock(slotStart)}")
                        }
                    }, Modifier.weight(2f).then(h), enabled = !busy && ready) { KeyIcon(Icon.CHECK) }
                }
            }
            is Pane.SlotOpen -> {
                val t = m.item
                val td = today
                Stats(buildList {
                    add("horário" to span(t).ifEmpty { "sem horário" })
                    add("dias" to daysOf(t))
                    if (t.state != null) add("hoje" to when (t.state) {
                        "done" -> if (t.onTime) "vv · feito no horário" else "v · feito no dia"
                        "now" -> "agora · até ${clock(t.end ?: t.start)} +${td?.graceMinutes ?: 30}min"
                        "missed" -> "passou"
                        else -> "mais tarde"
                    })
                    add("vv (horário)" to "+${td?.pointsOnTime ?: 100} pts · +${td?.tokensOnTime ?: 2}t · hp poupado")
                    add("v (no dia)" to "+${td?.points ?: 50} pts · +${td?.tokensDay ?: 1}t · hp poupado")
                })
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val h = Modifier.heightIn(min = 2.8.remDp)
                    val id = t.id
                    CompositionLocalProvider(LocalInk provides Ink.danger) {
                        Key({
                            if (id == null) return@Key
                            busyRun { Api.deleteAgendaItem(id); press(0); loadSchedule(); loadCycles(); mode = if (m.fromWeek) Pane.Week else Pane.Schedule }
                        }, Modifier.weight(1f).then(h), enabled = !busy && id != null) { KeyIcon(Icon.TRASH) }
                    }
                    Key({
                        if (id == null) return@Key
                        pickTime(t.start ?: "") { newStart ->
                            pickTime(t.end ?: newStart) { newEnd ->
                                busyRun {
                                    val updated = Api.updateSlot(id, newStart, newEnd)
                                    press(8); loadSchedule(); loadCycles()
                                    mode = Pane.SlotOpen(updated.copy(state = t.state, onTime = t.onTime, actionName = t.actionName), m.fromWeek)
                                }
                            }
                        }
                    }, Modifier.weight(4f).then(h), enabled = !busy && id != null) { KeyIcon(Icon.CLOCK, 16.dp); KeyText("alterar horário") }
                }
            }
            Pane.Records -> {
                val logsList = day?.logs.orEmpty()
                val totalEntries = logsList.size + 1
                val perPage = maxOf(1, floor((info.height.value - 64) / (ROW_DP + 8)).toInt())
                val count = maxOf(1, ceil(totalEntries / perPage.toFloat()).toInt())
                if (pages != count) pages = count
                if (page >= count) page = count - 1
                if (cycle != null) CycleSteps(cycle.acted, cycle.todo, cycle.thoughts, cycle.logs, cycle.dayThought, cycle.complete)
                val sub = Type.row.copy(fontSize = 0.72.rem, color = Color.White.copy(alpha = 0.55f))
                Column(
                    Modifier.fillMaxWidth().drawBehind {
                        val x = (0.7 * 18 + 5.5).dp.toPx()
                        drawLine(ink.copy(alpha = 0.35f), Offset(x, 0f), Offset(x, size.height), 1.5.dp.toPx())
                    },
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val start = page * perPage
                    for (idx in start until minOf(totalEntries, start + perPage)) {
                        if (idx < logsList.size) {
                            val lg = logsList[idx]
                            ListRow({ openThought(lg) }, minHeight = 3.1.remDp) {
                                Node(lg.thought != null)
                                Tag(clockOf(lg.timestamp))
                                if (lg.agendaItem != null) OnTime(lg.onTime)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(0.15.remDp)) {
                                    BasicText(caps(lg.content), style = Type.row, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val th = lg.thought
                                    val said = th?.let { t -> listOfNotNull(t.media?.title, t.content.ifEmpty { null }).joinToString(" · ") }
                                    BasicText(said ?: "sem thought", style = if (th != null) sub.copy(color = ink) else sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        } else {
                            ListRow({ openThought(null) }, minHeight = 3.1.remDp, dashed = day?.dayThought == null) {
                                Node(day?.dayThought != null, diamond = true)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(0.15.remDp)) {
                                    BasicText("THOUGHT DO DIA", style = Type.row, maxLines = 1)
                                    BasicText(day?.dayThought?.content ?: "toque para escrever", style = if (day?.dayThought != null) sub.copy(color = ink) else sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
            is Pane.Thought -> {
                LaunchedEffect(m) { runCatching { field.requestFocus() } }
                Field(draft, { draft = it }, "escreva…", Modifier.weight(1f).heightIn(min = 6.remDp).focusRequester(field), singleLine = false)
                val kind = m.log?.kind
                if (m.log != null && kind != null) {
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
                        Box(Modifier.weight(1f)); Box(Modifier.weight(1f))
                    }
                    Key({
                        val d = day ?: return@Key
                        busyRun {
                            val said = Api.setThought(d.date, draft, m.log?.id, if (m.log != null) tag?.id else null)
                            press(8); loadDay()
                            m.log?.kind?.let { loadTitles(it) }
                            mode = Pane.Records
                            val done = day?.cycle?.complete == true
                            val media = said.media
                            message = when {
                                done -> listOf("ciclo completo")
                                media != null && media.canPatch -> listOf(media.title, "${media.days} dias · pode virar patch em mídias")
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
                        press(8); loadTitles(m.kind)
                        tag = MediaTag(made.id, made.kind, made.title, made.status)
                        mode = Pane.Thought(m.log)
                    }
                }, Modifier.fillMaxWidth().heightIn(min = 2.8.remDp), enabled = !busy && q.isNotEmpty() && !exact) {
                    KeyIcon(Icon.PLUS, 16.dp); KeyText(if (q.isEmpty()) "criar título" else "criar \"$q\"", Type.key.copy(fontSize = 0.7.rem))
                }
            }
            is Pane.Journal -> {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (logs in listOf(false, true)) Key(
                        { press(4); journalLogs = logs; page = 0 },
                        Modifier.weight(1f).heightIn(min = 2.6.remDp).testTag(if (logs) "journal-logs" else "journal-thoughts"),
                        on = journalLogs == logs,
                    ) {
                        KeyText(if (logs) "logs" else "thoughts", Type.key.copy(fontSize = 0.7.rem))
                    }
                }
                val j = m.journal
                val text = if (journalLogs) j.logs.ifEmpty { "nada registrado neste dia" } else j.thoughts.ifEmpty { "nenhum thought neste dia" }
                val lines = text.split("\n").flatMap { if (it.length <= 44) listOf(it) else it.chunked(44) }
                val perPage = maxOf(4, floor((info.height.value - 72) / 24f).toInt())
                val count = maxOf(1, ceil(lines.size / perPage.toFloat()).toInt())
                if (pages != count) pages = count
                if (page >= count) page = count - 1
                BasicText(
                    lines.drop(page * perPage).take(perPage).joinToString("\n"),
                    Modifier.weight(1f).fillMaxWidth().border(1.5.dp, ink).padding(0.7.remDp),
                    style = TextStyle(fontFamily = Mono, fontSize = 0.75.rem, lineHeight = 1.5.rem * 0.75f, color = Color.White),
                    overflow = TextOverflow.Clip,
                )
            }
            Pane.Cycles -> CyclesListBody(cycles, info, page, { if (pages != it) pages = it }) { press(6); mode = Pane.CycleOpen(it) }
            is Pane.CycleOpen -> CycleOpenBody(
                m.item, busy,
                onGoSchedule = { press(4); go(Pane.Schedule); scope.launch { loadSchedule() } },
                onComplete = {
                    busyRun {
                        val done = Api.completeCycle(m.item.id)
                        Sfx.gains(); Bus.bumpUser(); loadCycles(); loadSchedule()
                        mode = Pane.CycleOpen(done)
                        message = listOf("+${done.reward} pontos", "próxima lua: ${short(done.dueDate)}")
                    }
                },
                onDelete = {
                    busyRun { Api.deleteCycle(m.item.id); press(0); loadCycles(); mode = Pane.Cycles }
                },
            )
            Pane.NewCycle -> NewCycleBody(
                cycleTitle, { cycleTitle = it }, cycleMoons, { press(7); cycleMoons = it },
                cycleKind, { press(7); cycleKind = it }, cycleDue, { pickDate { cycleDue = it } },
                busy, field,
            ) {
                busyRun {
                    Api.createCycle(cycleTitle, cycleMoons, cycleDue.ifEmpty { null }, cycleKind)
                    press(8); loadCycles(); mode = Pane.Cycles
                }
            }
            Pane.Tokens -> TokensHistoryBody(
                tokenHist, tokensArchive, { press(4); tokensArchive = it; page = 0 }, info, page,
                { if (pages != it) pages = it },
                onOpenLive = { press(6); page = 0; mode = Pane.TokenDayOpen(live = it) },
                onOpenArchive = { press(6); page = 0; mode = Pane.TokenDayOpen(archive = it) },
            )
            is Pane.TokenDayOpen -> TokenDayDetailBody(m.live, m.archive, info, page) { if (pages != it) pages = it }
            Pane.Todos -> {
                val perPage = maxOf(1, floor((info.height.value - 20) / (ROW_DP + 8)).toInt())
                val count = maxOf(1, ceil(todos.size / perPage.toFloat()).toInt())
                if (pages != count) pages = count
                if (page >= count) page = count - 1
                if (todos.isEmpty()) Empty("nenhum to-do · toque + para criar")
                for (t in todos.drop(page * perPage).take(perPage)) {
                    TodoRow(t) { press(6); from = null; mode = Pane.TodoOpen(t) }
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
                                Sfx.gains(); Bus.bumpUser(); loadPlan(); loadDay(); back()
                                message = listOf("+${r.reward} pontos", if (r.late) "concluído com atraso" else "concluído")
                            }
                        }, Modifier.weight(3f).heightIn(min = 2.8.remDp), enabled = !busy) { KeyIcon(Icon.CHECK); KeyText("concluir") }
                    }
                }
            }
            Pane.NewTodo -> {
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
                            mode = if (p != null) Pane.ProjectOpen(projects.find { it.id == p.id } ?: p) else Pane.Todos
                            heard(said.lines)
                        }
                    }, Modifier.weight(3f).then(h), enabled = !busy && title.isNotBlank()) { KeyIcon(Icon.CHECK) }
                }
            }
            Pane.Projects -> {
                val perPage = maxOf(1, floor((info.height.value - 20) / (ROW_DP + 8)).toInt())
                val count = maxOf(1, ceil(projects.size / perPage.toFloat()).toInt())
                if (pages != count) pages = count
                if (page >= count) page = count - 1
                if (projects.isEmpty()) Empty("nenhum projeto · toque + para criar")
                for (p in projects.drop(page * perPage).take(perPage)) {
                    ListRow({ press(6); mode = Pane.ProjectOpen(p) }, Modifier.alpha(if (!p.active && !p.emblem) 0.55f else 1f)) {
                        IconView(if (p.emblem) Icon.STAR else if (p.active) Icon.PLAY else Icon.PAUSE, ink, 14.dp)
                        Grow(p.name)
                        Tag("${p.stats.todosDone}/${p.stats.todos}")
                    }
                }
            }
            is Pane.ProjectOpen -> {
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
                for (t in its.sortedBy { it.done }.take(room)) TodoRow(t) { press(6); from = p; mode = Pane.TodoOpen(t) }
                if (its.size > room) Small("+${its.size - room} to-dos")
                if (!p.emblem) ListRow({ newTodo(p) }, dashed = true) {
                    IconView(Icon.PLUS, ink, 14.dp); Grow(caps("to-do"), Type.row.copy(color = ink))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val h = Modifier.heightIn(min = 2.8.remDp)
                    Key({ busyRun { Api.deleteProject(p.id); mode = Pane.Projects; press(5); loadPlan() } }, Modifier.weight(1f).then(h), enabled = !busy) { KeyIcon(Icon.TRASH) }
                    if (!p.emblem) {
                        Key({ busyRun { mode = Pane.ProjectOpen(Api.setProjectActive(p.id, !p.active)); press(5); loadPlan() } }, Modifier.weight(1f).then(h), enabled = !busy) {
                            KeyIcon(if (p.active) Icon.PAUSE else Icon.PLAY)
                        }
                        Box(Modifier.weight(1f))
                        Key({
                            busyRun {
                                val ended = Api.endProject(p.id)
                                Sfx.gains(); mode = Pane.ProjectOpen(ended)
                                message = listOf("emblema", if (ended.outcome == "completed") "projeto completado" else "projeto finalizado")
                                press(5); loadPlan()
                            }
                        }, Modifier.weight(3f).then(h), enabled = !busy) { KeyIcon(Icon.FLAG); KeyText("emblema") }
                    }
                }
            }
            Pane.NewProject -> {
                LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
                Field(title, { title = it }, "nome do projeto", Modifier.focusRequester(field), maxLength = 128)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val h = Modifier.heightIn(min = 2.8.remDp)
                    Key({ pickDate { deadline = it } }, Modifier.weight(1f).then(h), on = deadline.isNotEmpty()) { KeyIcon(Icon.FLAG, 16.dp) }
                    Box(Modifier.weight(2f))
                    Key({ busyRun { val said = Api.createProject(title, deadline.ifEmpty { null }); press(8); loadPlan(); mode = Pane.Projects; heard(said.lines) } },
                        Modifier.weight(3f).then(h), enabled = !busy && title.isNotBlank()) { KeyIcon(Icon.CHECK) }
                }
            }
            Pane.Titles -> {
                val perPage = maxOf(1, floor((info.height.value - 20) / (ROW_DP + 8)).toInt())
                val count = maxOf(1, ceil(allTitles.size / perPage.toFloat()).toInt())
                if (pages != count) pages = count
                if (page >= count) page = count - 1
                if (allTitles.isEmpty()) Empty("nenhum título · eles nascem nos thoughts")
                for (t in allTitles.drop(page * perPage).take(perPage)) {
                    ListRow({ press(6); mode = Pane.TitleOpen(t) }, Modifier.alpha(if (t.status == "ativo") 1f else 0.6f)) {
                        if (titleKind == null) Tag(KIND_LABEL[t.kind] ?: t.kind)
                        Grow(t.title)
                        if (t.patchActionId != null) IconView(Icon.TREE, ink, 14.dp)
                        else if (t.canPatch) IconView(Icon.STAR, ink, 14.dp)
                        if (t.days > 0) Tag("${t.days}d")
                        Tag(t.status)
                    }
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
                            Sfx.gains(); Bus.bumpUser(); mode = Pane.TitleOpen(r.media)
                            message = listOf("patch", "${KIND_LABEL[t.kind] ?: t.kind} · ${t.title} tem ação própria")
                        }
                    }, Modifier.weight(3f).then(h), enabled = !busy && t.canPatch) { KeyIcon(Icon.TREE); KeyText("virar patch") }
                }
            }
            Pane.Archive -> ArchiveListBody(
                docs, docCategory, { press(4); docCategory = it; page = 0 }, info, page,
                { if (pages != it) pages = it },
            ) { meta ->
                busyRun {
                    press(6)
                    val loaded = Api.journalDoc(meta.docKey)
                    page = 0
                    mode = Pane.DocOpen(loaded)
                }
            }
            is Pane.DocOpen -> DocItemsBody(m.doc, info, page, { if (pages != it) pages = it }) { idx, it ->
                press(6); page = 0; mode = Pane.DocEntryOpen(m.doc, idx, it)
            }
            is Pane.DocEntryOpen -> DocEntryBody(
                m.doc, m.index, m.item, info, page, busy,
                { if (pages != it) pages = it },
                onCycleConselho = { status, done ->
                    busyRun {
                        val updated = Api.updateJournalItem(m.doc.docKey, m.index, buildJsonObject {
                            put("status", JsonPrimitive(status))
                            put("done", JsonPrimitive(done))
                        })
                        press(5)
                        val refreshed = docItems(updated).getOrNull(m.index)
                        mode = if (refreshed != null) Pane.DocEntryOpen(updated, m.index, refreshed) else Pane.DocOpen(updated)
                    }
                },
                onDeleteItem = {
                    busyRun {
                        val updated = Api.deleteJournalItem(m.doc.docKey, m.index)
                        press(0); page = 0; mode = Pane.DocOpen(updated)
                    }
                },
            )
            is Pane.NewDocEntry -> NewDocEntryBody(
                m.doc, title, { title = it }, bodyDraft, { bodyDraft = it }, busy, field,
            ) {
                busyRun {
                    val obj = buildJsonObject {
                        put("title", JsonPrimitive(title.trim()))
                        if (bodyDraft.isNotBlank()) put("text", JsonPrimitive(bodyDraft.trim()))
                        if (m.doc.docKey == "conselho") {
                            put("status", JsonPrimitive("ESPERA"))
                            put("done", JsonPrimitive(false))
                        }
                    }
                    val updated = Api.addJournalItem(m.doc.docKey, obj)
                    press(8); page = 0; mode = Pane.DocOpen(updated)
                }
            }
        }
    }
}

/** A big icon navigation tile of the Agenda Hub. */
@Composable
private fun HubKey(
    icon: Icon,
    label: String,
    sub: String,
    modifier: Modifier = Modifier,
    alert: Boolean = false,
    tag: String = "",
    onClick: () -> Unit,
) {
    val ink = LocalInk.current
    Key(onClick, modifier.then(if (tag.isNotEmpty()) Modifier.testTag(tag) else Modifier)) {
        Box(Modifier.fillMaxWidth().fillMaxHeight().padding(vertical = 6.dp, horizontal = 6.dp)) {
            Column(
                Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                IconView(icon, if (alert) Ink.late else ink, 26.dp)
                BasicText(caps(label), style = Type.key.copy(fontSize = 0.72.rem, color = ink), maxLines = 1)
                BasicText(sub, style = Type.row.copy(fontSize = 0.62.rem, color = if (alert) Ink.late else Color.White.copy(alpha = 0.6f)), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (alert) {
                val pulse = rememberInfiniteTransition(label = "hubAlert")
                val a by pulse.animateFloat(1f, 0.2f, infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse), label = "a")
                Box(Modifier.align(Alignment.TopEnd).size(8.dp).alpha(a).background(Ink.late))
            }
        }
    }
}

@Composable
private fun TodoRow(todo: Todo, onClick: () -> Unit) {
    val ink = LocalInk.current
    ListRow(onClick, Modifier.alpha(if (todo.done) 0.55f else 1f)) {
        IconView(if (todo.done) Icon.CHECK else Icon.SQUARE, if (todo.done) ink else Color.White.copy(alpha = 0.5f), 14.dp)
        Grow(todo.title)
        if (todo.late && !todo.done) BasicText(
            "ATRASO",
            Modifier.border(1.dp, Ink.late).padding(horizontal = 0.35.remDp, vertical = 0.1.remDp),
            style = Type.row.copy(fontSize = 0.62.rem, color = Ink.late),
        ) else if (todo.deadline != null && !todo.done) {
            Tag(short(todo.deadline), Color.White.copy(alpha = 0.6f))
        }
        Tag(if (todo.done) "+${todo.reward}" else "${todo.actions.count { a -> a.acted }}/${todo.actions.size}")
    }
}

@Composable
private fun Node(on: Boolean, diamond: Boolean = false) {
    val ink = LocalInk.current
    val shape = if (diamond) androidx.compose.ui.graphics.RectangleShape else androidx.compose.foundation.shape.CircleShape
    Box(
        Modifier.size(11.dp).then(if (diamond) Modifier.rotate(45f) else Modifier)
            .background(if (on) ink else Color.Black, shape).border(1.5.dp, ink, shape),
    )
}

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
