package com.evove.app.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.evove.app.Bus
import com.evove.app.Evove
import com.evove.app.api.Api
import com.evove.app.api.InnerProfile
import com.evove.app.api.SaveCode
import com.evove.app.sound.Sfx
import com.evove.app.ui.Big
import com.evove.app.ui.DarkScreen
import com.evove.app.ui.Empty
import com.evove.app.ui.Field
import com.evove.app.ui.Glyph
import com.evove.app.ui.GlyphView
import com.evove.app.ui.Glyphs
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
import com.evove.app.ui.Mono
import com.evove.app.ui.Small
import com.evove.app.ui.Stats
import com.evove.app.ui.Tag
import com.evove.app.ui.Ticks
import com.evove.app.ui.Type
import com.evove.app.ui.caps
import com.evove.app.ui.rem
import com.evove.app.ui.remDp
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.floor

// The first screen: who is using the app, which mode to enter, the inner users
// ("usuários") of this login — which swap only progression (actions, attribute
// ranks, points, engine) while sharing the login's single set of logs & journal
// — and the EVS1 save code. For a brand-new set of logs, switch/create another
// login via the Accounts key.

enum class Mode { EVOVE, SANDBOX, JOURNEY }

private sealed interface StartPane {
    data object Modes : StartPane
    data object Profiles : StartPane
    data object NewProfile : StartPane
    data class ProfileOpen(val item: InnerProfile) : StartPane
    data object Save : StartPane
    data object Load : StartPane
}

private const val PROFILE_ROW_DP = 50

@Composable
fun StartScreen(username: String, onMode: (Mode) -> Unit, onAccounts: () -> Unit) {
    var pane by remember { mutableStateOf<StartPane>(StartPane.Modes) }
    var save by remember { mutableStateOf<SaveCode?>(null) }
    var profiles by remember { mutableStateOf<List<InnerProfile>>(emptyList()) }
    var loginLogs by remember { mutableIntStateOf(0) }
    var newName by remember { mutableStateOf("") }
    var typed by remember { mutableStateOf("") }
    var page by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<List<String>>(emptyList()) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = remember { context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager }

    suspend fun loadProfiles() {
        runCatching { Api.profiles() }.onSuccess {
            profiles = it.items
            loginLogs = it.logs
        }
    }

    LaunchedEffect(username) {
        Sfx.powerOn()
        Evove.refresh()
        loadProfiles()
    }

    fun open(p: StartPane) {
        Sfx.tap(4)
        message = emptyList()
        page = 0
        pane = p
        if (p == StartPane.Save) {
            save = null
            scope.launch {
                try { save = Api.saveCode() } catch (e: Exception) { message = listOf("save", e.message ?: "erro") }
            }
        } else if (p == StartPane.Profiles) {
            scope.launch { loadProfiles() }
        }
    }

    fun copy() {
        val s = save ?: return
        clipboard?.setPrimaryClip(ClipData.newPlainText("evove", s.code))
        Sfx.gains()
        message = listOf("copiado", "${s.length} letras")
    }

    fun mount() {
        if (busy || typed.isBlank()) return
        busy = true
        scope.launch {
            try {
                Evove.apply(Api.mountSave(typed))
                typed = ""
                Sfx.gains()
                Bus.bumpUser()
                loadProfiles()
                message = listOf("save montado", "ranks, atributos e ações carregados")
                pane = StartPane.Modes
            } catch (e: Exception) {
                message = listOf("save", e.message ?: "não reconhecido")
            } finally {
                busy = false
            }
        }
    }

    fun runProfile(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() } catch (e: Exception) { message = listOf("usuário", e.message ?: "erro") } finally { busy = false }
        }
    }

    fun back() {
        message = emptyList()
        pane = when (pane) {
            StartPane.NewProfile, is StartPane.ProfileOpen -> StartPane.Profiles
            else -> StartPane.Modes
        }
    }

    BackHandler(enabled = pane != StartPane.Modes) { back() }

    val view = Evove.view
    val modes = view?.modes
    val activeProfile = profiles.find { it.active }
    val p = pane
    DarkScreen(
        Ink.act, display = 0.2f,
        displayContent = {
            when {
                message.isNotEmpty() -> Message(message)
                p == StartPane.Profiles -> {
                    Big("usuários")
                    Small("${caps(username)} · $loginLogs logs compartilhados · só muda progresso")
                }
                p == StartPane.NewProfile -> {
                    Big("novo usuário")
                    Small("começa sem ações nem ranks · mantém seus logs")
                }
                p is StartPane.ProfileOpen -> {
                    Big(p.item.name)
                    Small("${p.item.actions} ações · ${p.item.marks} marcas · ${p.item.attributes} atributos")
                }
                else -> {
                    Big("evove", size = 2f)
                    Small(
                        listOfNotNull(
                            caps(username),
                            activeProfile?.takeIf { profiles.size > 1 }?.let { caps(it.name) },
                            view?.entity?.name ?: if (view != null) "sem entidade" else null,
                        ).joinToString(" · "),
                    )
                }
            }
        },
        bar = {
            if (p == StartPane.Modes || p == StartPane.Save || p == StartPane.Load) {
                Key({ Sfx.tap(5); onAccounts() }, Modifier.at(1).testTag("accounts")) { KeyIcon(Icon.USER) }
                Key({ open(StartPane.Profiles) }, Modifier.at(2).testTag("profiles")) { KeyIcon(Icon.DICE) }
                Key({ open(StartPane.Save) }, Modifier.at(3), on = p == StartPane.Save) { KeyIcon(Icon.SCAN) }
                Key({ open(StartPane.Load) }, Modifier.at(4), on = p == StartPane.Load) { KeyIcon(Icon.DOWN) }
                Key({ Sfx.tap(0); onMode(Mode.EVOVE) }, Modifier.at(6)) { KeyIcon(Icon.CIRCLE, 16.dp) }
            } else {
                Key({ Sfx.tap(0); back() }, Modifier.at(1, 2)) { KeyIcon(Icon.LEFT) }
                if (p == StartPane.Profiles) {
                    Key({ Sfx.tap(6); newName = ""; message = emptyList(); pane = StartPane.NewProfile }, Modifier.at(5).testTag("new-profile")) { KeyIcon(Icon.PLUS) }
                }
                Key({ Sfx.tap(0); onMode(Mode.EVOVE) }, Modifier.at(6)) { KeyIcon(Icon.CIRCLE, 16.dp) }
            }
        },
    ) { info ->
        val ink = LocalInk.current
        val h = Modifier.heightIn(min = 2.8.remDp)
        when (p) {
            StartPane.Modes -> {
                val story = view?.story
                ModeKey(
                    Glyphs.act, Ink.act, "evove",
                    if (story != null && !story.done) "tutorial ${story.at}/${story.of}" else "o seu evove",
                    enabled = true, alert = false, tag = "mode-evove",
                ) { onMode(Mode.EVOVE) }
                ModeKey(
                    Glyphs.act, Ink.sandbox, "sandbox",
                    if (modes?.sandbox == true) "tudo liberado, nada custa" else "termine o tutorial",
                    enabled = modes?.sandbox == true, alert = false, tag = "mode-sandbox",
                ) { onMode(Mode.SANDBOX) }
                ModeKey(
                    Glyphs.journey, Ink.journey, "jornada",
                    when {
                        modes?.journeyEnding == "free" -> "livre"
                        modes?.journeyEnding != null -> "só um código"
                        modes?.journeyAlert == true -> "alguém espera por você"
                        modes?.journey == true -> "explorando sozinho"
                        else -> "abre no evove"
                    },
                    enabled = modes?.journey == true, alert = modes?.journeyAlert == true, tag = "mode-journey",
                ) { onMode(Mode.JOURNEY) }
            }
            StartPane.Profiles -> {
                val perPage = maxOf(1, floor((info.height.value - 64) / (PROFILE_ROW_DP + 8)).toInt())
                val pages = maxOf(1, ceil(profiles.size / perPage.toFloat()).toInt())
                val at = page % pages
                if (profiles.isEmpty()) Empty("carregando…")
                for (prof in profiles.drop(at * perPage).take(perPage)) {
                    ListRow({ Sfx.tap(6); pane = StartPane.ProfileOpen(prof) }, Modifier.testTag("profile-${prof.id}")) {
                        IconView(if (prof.active) Icon.CHECK else Icon.USER, ink, 16.dp)
                        Grow(prof.name, upper = true)
                        Tag("${prof.actions}a · ${prof.marks}m")
                        if (prof.active) Tag("em uso", Ink.gold)
                    }
                }
                if (pages > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Ticks(pages, at, Modifier.weight(1f))
                    Key({ Sfx.tap(2); page = (page + 1) % pages }, Modifier.weight(1f).then(h)) { KeyIcon(Icon.DOWN) }
                }
                Small("para um novo conjunto de logs, crie outro login em contas")
            }
            StartPane.NewProfile -> {
                Label("novo usuário em ${caps(username)}")
                Field(newName, { newName = it }, "nome (opcional)", maxLength = 48, keyboard = KeyboardOptions(imeAction = ImeAction.Done))
                Small("muda apenas ações desbloqueadas, atributos, ranks e o evove. os logs do login continuam intactos.")
                Key({
                    runProfile {
                        val r = Api.createProfile(newName.ifBlank { null })
                        r.engine?.let { Evove.apply(it) }
                        profiles = r.items
                        Bus.bumpUser()
                        Sfx.gains()
                        pane = StartPane.Profiles
                        message = listOf(r.profile?.name ?: "criado", "novo progresso · logs mantidos")
                    }
                }, Modifier.fillMaxWidth().then(h).testTag("create-profile-confirm"), enabled = !busy) {
                    KeyIcon(Icon.CHECK); KeyText(if (busy) "…" else "criar e usar")
                }
            }
            is StartPane.ProfileOpen -> {
                val prof = p.item
                Stats(listOf(
                    "ações" to "${prof.actions}",
                    "atributos" to "${prof.attributes}",
                    "marcas" to "${prof.marks}",
                    "pontos · tokens" to "${prof.points} pts · ${prof.tokens}t",
                    "logs do login" to "$loginLogs (compartilhados)",
                ))
                if (!prof.active) {
                    Key({
                        runProfile {
                            val r = Api.useProfile(prof.id)
                            r.engine?.let { Evove.apply(it) }
                            profiles = r.items
                            Bus.bumpUser()
                            Sfx.gains()
                            pane = StartPane.Profiles
                            message = listOf(prof.name, "em uso · logs mantidos")
                        }
                    }, Modifier.fillMaxWidth().then(h).testTag("use-profile"), enabled = !busy) {
                        KeyIcon(Icon.CHECK); KeyText("usar este usuário")
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CompositionLocalProvider(LocalInk provides Ink.danger) {
                        Key({
                            runProfile {
                                val r = Api.resetProfile(prof.id)
                                r.engine?.let { Evove.apply(it) }
                                profiles = r.items
                                Bus.bumpUser()
                                Sfx.gains()
                                pane = StartPane.Profiles
                                message = listOf("reiniciado", "só progresso zerado · logs mantidos")
                            }
                        }, Modifier.weight(2f).then(h), enabled = !busy) {
                            KeyIcon(Icon.SHUFFLE, 16.dp); KeyText("zerar progresso", Type.key.copy(fontSize = 0.66.rem))
                        }
                        if (profiles.size > 1) {
                            Key({
                                runProfile {
                                    val r = Api.deleteProfile(prof.id)
                                    r.engine?.let { Evove.apply(it) }
                                    profiles = r.items
                                    Bus.bumpUser()
                                    Sfx.tap(0)
                                    pane = StartPane.Profiles
                                    message = listOf("apagado", "${prof.name} removido · logs mantidos")
                                }
                            }, Modifier.weight(1f).then(h), enabled = !busy) { KeyIcon(Icon.TRASH) }
                        }
                    }
                }
            }
            StartPane.Save -> {
                Label("save · o evove inteiro num código")
                val s = save
                BasicText(
                    s?.grouped ?: "…",
                    Modifier.fillMaxWidth().weight(1f, fill = false).border(1.5.dp, LocalInk.current).padding(0.7.remDp),
                    style = TextStyle(fontFamily = Mono, fontSize = 0.62.rem, color = Color.White, lineHeight = 0.95.rem),
                )
                if (s != null) Small("${s.actions} ações · ${s.attributes} atributos · sem patches, thoughts nem registros")
                Key(::copy, Modifier.fillMaxWidth().heightIn(min = 2.8.remDp), enabled = s != null) { KeyIcon(Icon.LINK); KeyText("copiar") }
            }
            StartPane.Load -> {
                Label("carregar save · substitui ranks, atributos e ações")
                Field(typed, { typed = it }, "cole o código aqui", singleLine = false,
                    keyboard = KeyboardOptions(imeAction = ImeAction.Done))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Key({
                        Sfx.tap(3)
                        clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.let { typed = it.toString() }
                    }, Modifier.weight(1f).heightIn(min = 2.8.remDp)) { KeyText("colar") }
                    CompositionLocalProvider(LocalInk provides Ink.danger) {
                        Key(::mount, Modifier.weight(1f).heightIn(min = 2.8.remDp), enabled = !busy && typed.isNotBlank()) {
                            KeyText(if (busy) "…" else "montar")
                        }
                    }
                }
            }
        }
    }
}

/** A mode to enter: its mark, its name, a line on where it stands; a blinking
 *  dot when something waits in it. */
@Composable
private fun ModeKey(glyph: Glyph, ink: Color, label: String, note: String, enabled: Boolean, alert: Boolean, tag: String, onClick: () -> Unit) {
    CompositionLocalProvider(LocalInk provides ink) {
        Key({ Sfx.tap(7); onClick() }, Modifier.fillMaxWidth().heightIn(min = 4.4.remDp).testTag(tag), enabled = enabled) {
            GlyphView(glyph, ink, 1.8.remDp)
            Column(Modifier.weight(1f).padding(start = 0.4.remDp), verticalArrangement = Arrangement.spacedBy(0.15.remDp)) {
                BasicText(caps(label), style = Type.key.copy(fontSize = 1.05.rem, color = ink))
                BasicText(note, Modifier.alpha(0.7f), style = Type.small.copy(fontSize = 0.7.rem))
            }
            if (alert) {
                val blink = rememberInfiniteTransition(label = "alert")
                val a by blink.animateFloat(1f, 0.15f, infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse), label = "a")
                Box(Modifier.padding(end = 0.4.remDp).size(10.dp).alpha(a).background(ink).align(Alignment.CenterVertically))
            }
        }
    }
}
