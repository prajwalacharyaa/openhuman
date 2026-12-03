package app.mochi.phone.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

/** What Mochi is doing or feeling: it shows on its face. */
enum class Mood { Idle, Listening, Thinking, Speaking, Sleepy, Happy, Surprised, Sad }

private const val VIEW_W = 120f
private const val VIEW_H = 112f
private val INK = Color(0xFF2A2522)
private val BODY = Color(0xFFFFFAF1)
private val LEAF = Color(0xFFFFC53D)
private val CHEEK = Color(0xFFFFB4A2)

// The portfolio site's Mochi (portfolio-site client/src/pages/bento/mascot.jsx), same shapes, viewBox 0 0 120 112.
private val bodyPath = PathParser().parsePathString(
    "M14 86 C 14 46, 36 22, 60 22 C 84 22, 106 46, 106 86 C 106 97, 95 101, 60 101 C 25 101, 14 97, 14 86 Z").toPath()
private val highlightPath = PathParser().parsePathString("M32 46 C 38 36, 46 31, 54 29").toPath()
private val leafPath = PathParser().parsePathString("M60 23 C 58 12, 64 6, 74 4 C 74 14, 69 21, 60 23 Z").toPath()
private val veinPath = PathParser().parsePathString("M60 23 C 63 17, 67 12, 71 8").toPath()
private val smilePath = PathParser().parsePathString("M54 73 Q 60 79 66 73").toPath()
private val bigSmilePath = PathParser().parsePathString("M50 71 Q 60 84 70 71").toPath()
private val frownPath = PathParser().parsePathString("M54 78 Q 60 72 66 78").toPath()
private val zPath = PathParser().parsePathString("M0 0 H8 L0 8 H8").toPath()
// an agent's badge, on Mochi's lower right: a pen (writer) or a shield (security)
private val penPath = PathParser().parsePathString("M84 96 L104 70 L110 75 L90 101 L82 103 Z").toPath()
private val shieldPath = PathParser().parsePathString(
    "M96 68 L110 73 C 110 88, 104 96, 96 101 C 88 96, 82 88, 82 73 Z").toPath()

/** How one of Mochi's specialist agents looks: Mochi's shape in their [color], with their [accessory]. */
data class AgentLook(val color: Color, val accessory: String)

/** Mochi (or an agent, in its colour) as a glowing orb whose light follows [mood]; a tap calls [onTap]. */
@Composable
fun Mascot(modifier: Modifier = Modifier, mood: Mood = Mood.Idle, look: AgentLook? = null, label: String = "Mochi",
           onTap: (() -> Unit)? = null) {
    // 2026-12-04: Mochi and its agents are lights now (the being on Home), not cartoon faces: an orb in the agent's
    // colour that breathes faster while thinking, sends rings out while speaking or listening, and dims when asleep
    val tint = look?.color ?: Color(0xFF7CA8FF)
    val m = Modifier.semantics { contentDescription = label }
    val tapped = if (onTap != null) m.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onTap) else m
    androidx.compose.foundation.layout.Box(modifier.then(tapped)) {
        Orb(Modifier.fillMaxSize(), busy = mood == Mood.Thinking || mood == Mood.Surprised,
            speaking = mood == Mood.Speaking || mood == Mood.Listening,
            tint = if (mood == Mood.Sleepy || mood == Mood.Sad) tint.copy(alpha = 0.55f) else tint)
    }
}

