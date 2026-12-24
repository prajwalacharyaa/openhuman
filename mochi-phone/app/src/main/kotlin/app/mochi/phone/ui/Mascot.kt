package app.mochi.phone.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/** What Mochi is doing or feeling: it shows in its light. */
enum class Mood { Idle, Listening, Thinking, Speaking, Sleepy, Happy, Surprised, Sad }

/** How one of Mochi's agents looks: its light's [color] ([accessory] is kept from the server's agent list, unused since the orbs). */
data class AgentLook(val color: Color, val accessory: String)

/** Mochi (or an agent, in its colour) as a glowing orb whose light follows [mood]; a tap calls [onTap]. */
@Composable
fun Mascot(modifier: Modifier = Modifier, mood: Mood = Mood.Idle, look: AgentLook? = null, label: String = "Mochi",
           onTap: (() -> Unit)? = null) {
    // 2026-12-04: Mochi and its agents are lights now (the being on Home), not cartoon faces: an orb in the agent's
    // colour that breathes faster while thinking, sends rings out while speaking or listening, and dims when asleep
    val tint = look?.color ?: LocalMochi.current.coral
    val m = Modifier.semantics { contentDescription = label }
    val tapped = if (onTap != null) m.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onTap) else m
    androidx.compose.foundation.layout.Box(modifier.then(tapped)) {
        Orb(Modifier.fillMaxSize(), busy = mood == Mood.Thinking || mood == Mood.Surprised,
            speaking = mood == Mood.Speaking || mood == Mood.Listening,
            tint = if (mood == Mood.Sleepy || mood == Mood.Sad) tint.copy(alpha = 0.55f) else tint)
    }
}

