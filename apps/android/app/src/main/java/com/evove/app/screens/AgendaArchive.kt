package com.evove.app.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.evove.app.api.CycleItem
import com.evove.app.api.JournalDoc
import com.evove.app.api.JournalDocMeta
import com.evove.app.api.TokenArchiveDay
import com.evove.app.api.TokenDay
import com.evove.app.api.TokenHistoryResponse
import com.evove.app.ui.BodyInfo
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
import com.evove.app.ui.Stats
import com.evove.app.ui.Tag
import com.evove.app.ui.Type
import com.evove.app.ui.caps
import com.evove.app.ui.rem
import com.evove.app.ui.remDp
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.math.ceil
import kotlin.math.floor

// Zero-scroll panes for the journal's lunar cycles (lua), token ledger
// (token-history), and converted JSON documents (journal_docs). Every list
// paginates cleanly via the bottom bar — no vertical scrolling anywhere.

private const val ARCHIVE_ROW_DP = 50
internal val DOC_CATEGORIES = listOf("registros", "rotina", "notas", "sistema")
internal val EDITABLE_DOCS = setOf("conselho", "sonho", "metas", "special_agenda", "norma", "escrita", "roupas", "dieta", "treino", "banho")
internal val CONSELHO_STATUSES = listOf("ESPERA", "APROVADO", "FEITO")

private fun JsonObject.str(key: String): String =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

private fun JsonObject.bool(key: String): Boolean =
    (this[key] as? JsonPrimitive)?.booleanOrNull ?: false

private fun JsonObject.arr(key: String): List<JsonElement> =
    (this[key] as? JsonArray)?.toList().orEmpty()

internal fun docItems(doc: JournalDoc): List<JsonObject> =
    (doc.payload["items"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

internal fun docItemTitle(kind: String, item: JsonObject): String = when (kind) {
    "active_data" -> {
        val d = item.str("date").takeIf { it.isNotEmpty() }?.let(::dateLabel) ?: item.str("date_raw")
        val sum = item.str("summary")
        if (sum.isNotEmpty()) "$d · $sum" else d
    }
    "journal" -> item.str("heading").ifEmpty { "entrada" }
    "token_history" -> item.str("date").takeIf { it.isNotEmpty() }?.let(::short) ?: item.str("date_raw")
    "agenda" -> "${item.str("group")} · ${item.str("label")}"
    else -> item.str("title").ifEmpty { item.str("label").ifEmpty { item.str("text").take(40) } }
}

internal fun docItemBadge(kind: String, item: JsonObject): String = when (kind) {
    "active_data" -> "${item.arr("items").size}"
    "journal" -> "${item.str("body").length}c"
    "token_history" -> item.arr("balances").lastOrNull()?.let { el ->
        val o = el as? JsonObject ?: return@let ""
        "${o.str("value")}${o.str("unit")}"
    }.orEmpty()
    "agenda" -> listOf(item.str("start"), item.str("end")).filter { it.isNotEmpty() }.joinToString("–")
    "conselho" -> item.str("status").ifEmpty { if (item.bool("done")) "FEITO" else "ESPERA" }
    "lua" -> "${item.str("moons")}L · ${short(item.str("due_date"))}"
    else -> item.str("meta").ifEmpty {
        val lines = item.arr("lines")
        if (lines.isNotEmpty()) "${lines.size}" else ""
    }
}

/** Expand any JSON doc item into readable lines for zero-scroll pagination. */
internal fun docItemLines(kind: String, item: JsonObject): List<String> = buildList {
    when (kind) {
        "active_data" -> {
            val wake = item.str("wake"); val sleep = item.str("sleep")
            if (wake.isNotEmpty() || sleep.isNotEmpty()) add("horário: $wake → $sleep")
            val sum = item.str("summary")
            if (sum.isNotEmpty()) add("em resumo: $sum")
            for (el in item.arr("items")) {
                val o = el as? JsonObject ?: continue
                val p = o.str("period")
                val prefix = if (p.isNotEmpty()) "$p · " else ""
                add(prefix + o.str("text"))
                for (n in o.arr("notes")) {
                    val s = (n as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                    if (s.isNotEmpty()) add("  - $s")
                }
            }
        }
        "journal" -> {
            val body = item.str("body")
            for (para in body.split("\n")) {
                val clean = para.trim()
                if (clean.isEmpty()) continue
                // chunk long paragraphs into ~42-char lines so pagination never clips
                clean.chunked(44).forEach { add(it.trim()) }
            }
        }
        "token_history" -> {
            for (el in item.arr("entries")) {
                val o = el as? JsonObject ?: continue
                val act = o.str("action")
                val d = o.str("delta")
                add(if (d.isNotEmpty()) "$act  $d" else act)
            }
            for (el in item.arr("balances")) {
                val o = el as? JsonObject ?: continue
                add("saldo: ${o.str("value")}${o.str("unit")}" + o.str("note").takeIf { it.isNotEmpty() }?.let { " [$it]" }.orEmpty())
            }
        }
        else -> {
            val status = item.str("status")
            if (status.isNotEmpty()) add("status: $status")
            val meta = item.str("meta")
            if (meta.isNotEmpty()) add(meta)
            val lines = item.arr("lines")
            if (lines.isNotEmpty()) {
                for (l in lines) {
                    val s = (l as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                    if (s.isNotEmpty()) s.chunked(44).forEach { add(it.trim()) }
                }
            } else {
                val txt = item.str("text")
                if (txt.isNotEmpty()) {
                    for (part in txt.split("\n")) {
                        val clean = part.trim()
                        if (clean.isNotEmpty()) clean.chunked(44).forEach { add(it.trim()) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ColumnScope.CyclesListBody(
    cycles: List<CycleItem>,
    info: BodyInfo,
    page: Int,
    onPages: (Int) -> Unit,
    onOpen: (CycleItem) -> Unit,
) {
    val ink = LocalInk.current
    val perPage = maxOf(1, floor((info.height.value - 24) / (ARCHIVE_ROW_DP + 8)).toInt())
    val count = maxOf(1, ceil(cycles.size / perPage.toFloat()).toInt())
    onPages(count)
    val at = page.coerceIn(0, count - 1)
    if (cycles.isEmpty()) Empty("nenhum ciclo lunar · toque + para criar")
    for (c in cycles.drop(at * perPage).take(perPage)) {
        ListRow({ onOpen(c) }, Modifier.testTag("cycle-row")) {
            IconView(Icon.MOON, if (c.overdue) Ink.late else ink, 16.dp)
            Grow(c.title)
            Tag("${c.moons}L", Color.White.copy(alpha = 0.65f))
            if (c.overdue) {
                BasicText(
                    if (c.daysLeft == 0) "HOJE" else "ATRASO",
                    Modifier.border(1.dp, Ink.late).padding(horizontal = 0.35.remDp, vertical = 0.1.remDp),
                    style = Type.row.copy(fontSize = 0.62.rem, color = Ink.late),
                )
            } else {
                Tag("${c.daysLeft}d")
            }
        }
    }
}

@Composable
internal fun ColumnScope.CycleOpenBody(
    c: CycleItem,
    busy: Boolean,
    onGoSchedule: () -> Unit,
    onComplete: () -> Unit,
    onDelete: () -> Unit,
) {
    val h = Modifier.heightIn(min = 2.8.remDp)
    Stats(buildList {
        add("ciclo" to "${c.moons} ${if (c.moons == 1) "lua" else "luas"} (~${(c.moons * 29.53).toInt()}d)")
        add("próxima data" to "${short(c.dueDate)} · ${when { c.daysLeft < 0 -> "${-c.daysLeft}d atrás"; c.daysLeft == 0 -> "hoje"; else -> "em ${c.daysLeft}d" }}")
        add("conclusões" to "${c.completions}")
        if (c.requiresAgenda) {
            add("regra" to "alterar a agenda no evove")
            add("status" to if (c.ready) "agenda alterada · pronto" else "altere a agenda primeiro")
        }
        c.note?.takeIf { it.isNotBlank() }?.let { add("nota" to it) }
    })
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CompositionLocalProvider(LocalInk provides Ink.danger) {
            Key(onDelete, Modifier.weight(1f).then(h), enabled = !busy) { KeyIcon(Icon.TRASH) }
        }
        if (c.requiresAgenda && !c.ready) {
            Key(onGoSchedule, Modifier.weight(4f).then(h).testTag("cycle-edit-agenda"), enabled = !busy) {
                KeyIcon(Icon.CLOCK, 16.dp); KeyText("alterar agenda")
            }
        } else {
            Key(onComplete, Modifier.weight(4f).then(h).testTag("cycle-complete"), enabled = !busy) {
                KeyIcon(Icon.CHECK, 16.dp); KeyText("concluir")
            }
        }
    }
}

@Composable
internal fun ColumnScope.NewCycleBody(
    title: String,
    onTitle: (String) -> Unit,
    moons: Int,
    onMoons: (Int) -> Unit,
    kind: String,
    onKind: (String) -> Unit,
    dueDate: String,
    onPickDate: () -> Unit,
    busy: Boolean,
    field: FocusRequester,
    onSave: () -> Unit,
) {
    LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
    Field(title, onTitle, "nome do ciclo (ex: nova agenda)", Modifier.focusRequester(field), maxLength = 128)
    Label("luas")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (m in listOf(1, 2, 3, 6)) {
            Key({ onMoons(m) }, Modifier.weight(1f).heightIn(min = 2.6.remDp), on = moons == m) {
                KeyText("${m}L")
            }
        }
    }
    Label("tipo")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((k, lbl) in listOf("agenda" to "agenda", "entertainment" to "lazer", "custom" to "livre")) {
            Key({ onKind(k) }, Modifier.weight(1f).heightIn(min = 2.6.remDp), on = kind == k) {
                KeyText(lbl, Type.key.copy(fontSize = 0.68.rem))
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val h = Modifier.heightIn(min = 2.8.remDp)
        Key(onPickDate, Modifier.weight(2f).then(h), on = dueDate.isNotEmpty()) {
            KeyIcon(Icon.CALENDAR, 16.dp); KeyText(if (dueDate.isNotEmpty()) short(dueDate) else "data", Type.key.copy(fontSize = 0.68.rem))
        }
        Key(onSave, Modifier.weight(3f).then(h), enabled = !busy && title.isNotBlank()) { KeyIcon(Icon.CHECK) }
    }
}

@Composable
internal fun ColumnScope.TokensHistoryBody(
    history: TokenHistoryResponse?,
    showArchive: Boolean,
    onToggleArchive: (Boolean) -> Unit,
    info: BodyInfo,
    page: Int,
    onPages: (Int) -> Unit,
    onOpenLive: (TokenDay) -> Unit,
    onOpenArchive: (TokenArchiveDay) -> Unit,
) {
    val ink = LocalInk.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Key({ onToggleArchive(false) }, Modifier.weight(1f).heightIn(min = 2.6.remDp).testTag("tokens-live"), on = !showArchive) {
            KeyText("evove (${history?.days?.size ?: 0})", Type.key.copy(fontSize = 0.68.rem))
        }
        Key({ onToggleArchive(true) }, Modifier.weight(1f).heightIn(min = 2.6.remDp).testTag("tokens-archive"), on = showArchive) {
            KeyText("arquivo (${history?.archive?.size ?: 0})", Type.key.copy(fontSize = 0.68.rem))
        }
    }
    val perPage = maxOf(1, floor((info.height.value - 64) / (ARCHIVE_ROW_DP + 8)).toInt())
    if (!showArchive) {
        val list = history?.days.orEmpty()
        val count = maxOf(1, ceil(list.size / perPage.toFloat()).toInt())
        onPages(count)
        val at = page.coerceIn(0, count - 1)
        if (list.isEmpty()) Empty("nenhum dia com tokens ainda")
        for (d in list.drop(at * perPage).take(perPage)) {
            ListRow({ onOpenLive(d) }) {
                Tag(dateLabel(d.date).ifEmpty { d.date })
                Grow("${d.entries.size} ${if (d.entries.size == 1) "ato" else "atos"}")
                if (d.gained > 0) Tag("+${d.gained}t", ink)
                if (d.spent > 0) Tag("−${d.spent}t", Ink.danger)
            }
        }
    } else {
        val list = history?.archive.orEmpty()
        val count = maxOf(1, ceil(list.size / perPage.toFloat()).toInt())
        onPages(count)
        val at = page.coerceIn(0, count - 1)
        if (list.isEmpty()) Empty("nenhum registro importado")
        for (d in list.drop(at * perPage).take(perPage)) {
            val bal = d.balances.lastOrNull()?.let { "${it.value}${it.unit}" }.orEmpty()
            ListRow({ onOpenArchive(d) }) {
                Tag(d.date?.let(::short)?.ifEmpty { d.dateRaw } ?: d.dateRaw)
                Grow(d.entries.take(3).joinToString(" · ") { it.action })
                if (bal.isNotEmpty()) Tag(bal)
            }
        }
    }
}

@Composable
internal fun ColumnScope.TokenDayDetailBody(
    live: TokenDay?,
    archive: TokenArchiveDay?,
    info: BodyInfo,
    page: Int,
    onPages: (Int) -> Unit,
) {
    val ink = LocalInk.current
    val perPage = maxOf(1, floor((info.height.value - 24) / (ARCHIVE_ROW_DP + 8)).toInt())
    if (live != null) {
        val list = live.entries
        val count = maxOf(1, ceil(list.size / perPage.toFloat()).toInt())
        onPages(count)
        val at = page.coerceIn(0, count - 1)
        if (list.isEmpty()) Empty("sem movimentos")
        for (e in list.drop(at * perPage).take(perPage)) {
            ListRow(null) {
                if (e.time.isNotEmpty()) Tag(e.time)
                if (e.mark != null) Tag(caps(e.mark), if (e.mark == "vv") Ink.gold else ink)
                Grow(caps(e.action))
                if (e.tokens != 0) Tag("${if (e.tokens > 0) "+" else "−"}${kotlin.math.abs(e.tokens)}t", if (e.tokens < 0) Ink.danger else ink)
            }
        }
    } else if (archive != null) {
        val list = archive.entries
        val count = maxOf(1, ceil(list.size / perPage.toFloat()).toInt())
        onPages(count)
        val at = page.coerceIn(0, count - 1)
        if (list.isEmpty()) Empty("sem movimentos")
        for (e in list.drop(at * perPage).take(perPage)) {
            val neg = e.delta?.trim()?.startsWith("-") == true
            ListRow(null) {
                Grow(caps(e.action))
                e.delta?.let { Tag(it, if (neg) Ink.danger else ink) }
            }
        }
    }
}

@Composable
internal fun ColumnScope.ArchiveListBody(
    docs: List<JournalDocMeta>,
    category: String?,
    onCategory: (String?) -> Unit,
    info: BodyInfo,
    page: Int,
    onPages: (Int) -> Unit,
    onOpen: (JournalDocMeta) -> Unit,
) {
    val ink = LocalInk.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val catLabels = mapOf("registros" to "logs", "rotina" to "rotina", "notas" to "notas", "sistema" to "sist.")
        for (cat in DOC_CATEGORIES) {
            Key({ onCategory(if (category == cat) null else cat) }, Modifier.weight(1f).heightIn(min = 2.4.remDp), on = category == cat) {
                KeyText(catLabels[cat] ?: cat, Type.key.copy(fontSize = 0.62.rem))
            }
        }
    }
    val filtered = if (category == null) docs else docs.filter { it.category == category }
    val perPage = maxOf(1, floor((info.height.value - 64) / (ARCHIVE_ROW_DP + 8)).toInt())
    val count = maxOf(1, ceil(filtered.size / perPage.toFloat()).toInt())
    onPages(count)
    val at = page.coerceIn(0, count - 1)
    if (filtered.isEmpty()) Empty("nenhum documento importado")
    for (d in filtered.drop(at * perPage).take(perPage)) {
        ListRow({ onOpen(d) }, Modifier.testTag("doc-${d.docKey}")) {
            IconView(Icon.BOOK, ink, 14.dp)
            Grow(d.title)
            Tag("${d.itemCount}")
        }
    }
}

@Composable
internal fun ColumnScope.DocItemsBody(
    doc: JournalDoc,
    info: BodyInfo,
    page: Int,
    onPages: (Int) -> Unit,
    onOpenItem: (Int, JsonObject) -> Unit,
) {
    val kind = doc.payload.str("kind").ifEmpty { doc.docKey }
    val items = docItems(doc)
    val perPage = maxOf(1, floor((info.height.value - 24) / (ARCHIVE_ROW_DP + 8)).toInt())
    val count = maxOf(1, ceil(items.size / perPage.toFloat()).toInt())
    onPages(count)
    val at = page.coerceIn(0, count - 1)
    if (items.isEmpty()) Empty("vazio")
    items.forEachIndexed { idx, it ->
        if (idx in (at * perPage) until ((at + 1) * perPage)) {
            val badge = docItemBadge(kind, it)
            val done = it.bool("done")
            ListRow({ onOpenItem(idx, it) }, Modifier.alpha(if (done) 0.55f else 1f)) {
                if (kind == "conselho") IconView(if (done) Icon.CHECK else Icon.SQUARE, if (done) LocalInk.current else Color.White.copy(alpha = 0.5f), 14.dp)
                Grow(docItemTitle(kind, it))
                if (badge.isNotEmpty()) Tag(badge)
            }
        }
    }
}

@Composable
internal fun ColumnScope.DocEntryBody(
    doc: JournalDoc,
    index: Int,
    item: JsonObject,
    info: BodyInfo,
    page: Int,
    busy: Boolean,
    onPages: (Int) -> Unit,
    onCycleConselho: (String, Boolean) -> Unit,
    onDeleteItem: () -> Unit,
) {
    val ink = LocalInk.current
    val kind = doc.payload.str("kind").ifEmpty { doc.docKey }
    val lines = docItemLines(kind, item)
    val editable = doc.docKey in EDITABLE_DOCS
    val reserved = if (editable) 76 else 24
    val perPage = maxOf(4, floor((info.height.value - reserved) / 24f).toInt())
    val count = maxOf(1, ceil(lines.size / perPage.toFloat()).toInt())
    onPages(count)
    val at = page.coerceIn(0, count - 1)
    val slice = lines.drop(at * perPage).take(perPage)
    Column(
        Modifier.weight(1f).fillMaxWidth().border(1.5.dp, ink).padding(0.7.remDp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (slice.isEmpty()) Empty("sem detalhes")
        for (line in slice) {
            BasicText(line, style = Type.row.copy(fontSize = 0.74.rem, color = Color.White), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    if (editable) {
        val h = Modifier.heightIn(min = 2.8.remDp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CompositionLocalProvider(LocalInk provides Ink.danger) {
                Key(onDeleteItem, Modifier.weight(1f).then(h), enabled = !busy) { KeyIcon(Icon.TRASH) }
            }
            if (kind == "conselho") {
                val cur = item.str("status").ifEmpty { "ESPERA" }
                val next = CONSELHO_STATUSES[(CONSELHO_STATUSES.indexOf(cur) + 1) % CONSELHO_STATUSES.size]
                Key({ onCycleConselho(next, next == "FEITO") }, Modifier.weight(4f).then(h), enabled = !busy) {
                    KeyIcon(Icon.CHECK, 16.dp); KeyText("status → $next", Type.key.copy(fontSize = 0.68.rem))
                }
            } else {
                Box(Modifier.weight(4f))
            }
        }
    }
}

@Composable
internal fun ColumnScope.NewDocEntryBody(
    doc: JournalDoc,
    title: String,
    onTitle: (String) -> Unit,
    body: String,
    onBody: (String) -> Unit,
    busy: Boolean,
    field: FocusRequester,
    onSave: () -> Unit,
) {
    LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
    Field(title, onTitle, "título", Modifier.focusRequester(field), maxLength = 128)
    Field(body, onBody, "detalhes (opcional)", Modifier.weight(1f).heightIn(min = 5.remDp), singleLine = false)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val h = Modifier.heightIn(min = 2.8.remDp)
        Key({ onTitle(""); onBody("") }, Modifier.weight(1f).then(h)) { KeyIcon(Icon.CROSS) }
        Key(onSave, Modifier.weight(4f).then(h), enabled = !busy && title.isNotBlank()) { KeyIcon(Icon.CHECK) }
    }
}
