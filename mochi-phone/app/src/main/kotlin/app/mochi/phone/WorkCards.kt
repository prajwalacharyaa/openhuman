package app.mochi.phone

import app.mochi.phone.ui.glassCard

import androidx.compose.ui.draw.drawBehind

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.mochi.phone.ui.Icons2
import app.mochi.phone.ui.LineIcon
import app.mochi.phone.ui.MuteFabIdle
import app.mochi.phone.ui.LocalMochi
import app.mochi.phone.ui.wallpaper
import app.mochi.phone.ui.Mascot
import app.mochi.phone.ui.MochiColors
import app.mochi.phone.ui.MochiTheme
import app.mochi.phone.ui.Mood
import app.mochi.phone.ui.Pill
import app.mochi.phone.ui.RoundButton
import app.mochi.phone.ui.Space
import app.mochi.phone.ui.Type
import app.mochi.phone.ui.io
import app.mochi.phone.ui.WhileVisible
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/* A request as a card and a step's full sheet: used by the agent page and the maps (kept from the old "What Mochi is
 * doing" page, removed 2026-12-06: Home shows that now). */

/** One request: what was asked, its models and tokens, and its steps (1–2 lines each, 3–4 with details on). */
@Composable
internal fun TaskCard(t: Doing.TaskView, detailed: Boolean, onOpen: (Doing.StepView) -> Unit) {
    val c = LocalMochi.current
    app.mochi.phone.ui.Glass(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), padding = Space.m) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Text(t.task?.text ?: "Mochi at work", style = Type.body.copy(fontWeight = Type.strong), color = c.ink, maxLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(DateUtils.getRelativeTimeSpanString(t.at).toString(), style = Type.small, color = c.muted)
        }
        if (t.models.isNotEmpty() || t.tokens.total > 0) Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            t.models.forEach { m -> Chip(m.replaceFirstChar { it.uppercase() }, c.blueBg, c.blueInk) }
            if (t.tokens.total > 0) Chip("${Doing.fmt(t.tokens.total)} tokens", c.field, c.muted)
        }
        // newest step at the top, the steps joined into one line of nodes; the newest pulses while the task runs
        val rev = t.steps.asReversed()
        Column {
            rev.forEachIndexed { i, s -> StepRow(s, detailed, i == 0, i == rev.size - 1, i == 0 && !t.finished) { onOpen(s) } }
        }
    }
}

@Composable
private fun Chip(text: String, bg: Color, ink: Color) {
    Text(text, style = Type.small, color = ink, modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(bg)
        .padding(horizontal = Space.s, vertical = 2.dp))
}

@Composable
private fun StepRow(s: Doing.StepView, detailed: Boolean, first: Boolean, last: Boolean, live: Boolean, onClick: () -> Unit) {
    val c = LocalMochi.current
    val e = s.step
    val ink = laneInk(c, e.lane)
    val beat = if (live) androidx.compose.animation.core.rememberInfiniteTransition(label = "step").animateFloat(0f, 1f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(1100),
            androidx.compose.animation.core.RepeatMode.Reverse), label = "b").value else 0f
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button, onClick = onClick)
        .drawBehind {
            val x = 6.dp.toPx()
            val y = 14.dp.toPx()
            if (!first) drawLine(c.line, androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(x, y), 1.5.dp.toPx())
            if (!last) drawLine(c.line, androidx.compose.ui.geometry.Offset(x, y), androidx.compose.ui.geometry.Offset(x, size.height), 1.5.dp.toPx())
            if (live) drawCircle(ink.copy(alpha = 0.35f * beat), (7f + 6f * beat).dp.toPx(), androidx.compose.ui.geometry.Offset(x, y))
            drawCircle(ink, 4.5.dp.toPx(), androidx.compose.ui.geometry.Offset(x, y))
        }
        .padding(vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Box(Modifier.size(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(e.text, style = Type.body, color = c.ink, maxLines = if (detailed) 3 else 2, overflow = TextOverflow.Ellipsis)
            // normal: one line of what happened; details on: the specifics and the latest few lines
            val lines = s.lines.map { it.text }
            if (detailed) {
                if (e.detail.isNotBlank() && e.detail != e.text) Mono(e.detail, 2)
                lines.takeLast(3).asReversed().forEach { Text("› $it", style = Type.small, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            } else {
                (lines.lastOrNull() ?: e.detail.takeIf { it.isNotBlank() && it != e.text })?.let {
                    Text(it, style = Type.small, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (e.model.isNotEmpty()) Text(Doing.describe(e.model, e.tokens), style = Type.small, color = c.blueInk, maxLines = 1)
            if (s.lines.size > (if (detailed) 3 else 1)) Text("Tap for all ${s.lines.size} lines", style = Type.small, color = c.blueInk)
        }
        Text(DateUtils.formatDateTime(LocalContext.current, e.at, DateUtils.FORMAT_SHOW_TIME), style = Type.small, color = c.muted)
    }
}

@Composable
private fun Mono(text: String, maxLines: Int) {
    val c = LocalMochi.current
    Text(text, style = Type.small.copy(fontFamily = FontFamily.Monospace), color = c.muted, maxLines = maxLines,
        overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(c.codeBg)
            .padding(horizontal = Space.s, vertical = 4.dp))
}

/** Everything that happened in one step, in a sheet that pulls up to full height and scrolls; × closes it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StepSheet(s: Doing.StepView, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    val scope = rememberCoroutineScope()
    var lines by remember(s.step.id) { mutableStateOf(s.lines) }
    LaunchedEffect(s.step.id) {
        io(scope, { Doing.step(ctx, s.step.id).filter { it.kind == "line" } }) { got -> if (got.size >= lines.size) lines = got }
    }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
        containerColor = c.bg, dragHandle = null) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Text(s.step.text, style = Type.title, color = c.ink)
                    Text(listOf(s.step.who, s.step.repo.takeIf { it.isNotBlank() },
                        DateUtils.formatDateTime(ctx, s.step.at, DateUtils.FORMAT_SHOW_TIME)).filterNotNull().joinToString(" · "),
                        style = Type.small, color = c.muted)
                }
                RoundButton(Icons2.Close, "Close", c.field, c.ink, 40.dp, onClose)
            }
            if (s.step.detail.isNotBlank()) Box(Modifier.padding(top = Space.s)) { Mono(s.step.detail, 12) }
            if (s.step.model.isNotEmpty()) Text(Doing.describe(s.step.model, s.step.tokens), style = Type.small, color = c.blueInk,
                modifier = Modifier.padding(top = Space.xs))
        }
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = Space.l, end = Space.l, bottom = Space.xxl),
            verticalArrangement = Arrangement.spacedBy(Space.s)) {
            if (lines.isEmpty()) item { Text("Nothing more happened in this step.", style = Type.body, color = c.muted) }
            items(lines, key = { it.id }) { l ->
                Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    Text(DateUtils.formatDateTime(ctx, l.at, DateUtils.FORMAT_SHOW_TIME), style = Type.small, color = c.muted)
                    Text(l.text, style = Type.body, color = c.ink, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

private fun laneInk(c: MochiColors, lane: String) = when (lane) {
    "voice", "phone" -> c.amberInk
    "brain", "helper" -> c.blueInk
    "memory" -> c.violetInk
    "web" -> c.greenInk
    else -> c.muted
}
