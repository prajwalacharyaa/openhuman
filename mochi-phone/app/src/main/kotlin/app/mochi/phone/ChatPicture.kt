package app.mochi.phone

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.mochi.phone.ui.LocalMochi
import app.mochi.phone.ui.Pill
import app.mochi.phone.ui.Space
import app.mochi.phone.ui.Type
import app.mochi.phone.ui.io

/** The link mochi-ring puts in the chat with a screenshot (`mochi-browse shot`): the picture's id. */
private val PICTURE = Regex("""\[[^\]]*]\(https://[^)\s]+/shot/([0-9a-f]{32})\)""")

internal fun pictureId(text: String): String? = PICTURE.find(text)?.groupValues?.get(1)
internal fun withoutPicture(text: String): String = text.replace(PICTURE, "").trim()

/** A screenshot in a chat: tap for full screen (pinch to zoom), then save it to the phone's gallery. */
@Composable
internal fun ChatPicture(id: String) {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    val scope = rememberCoroutineScope()
    var bytes by remember(id) { mutableStateOf<ByteArray?>(null) }
    var image by remember(id) { mutableStateOf<ImageBitmap?>(null) }
    var problem by remember(id) { mutableStateOf("") }
    var open by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        io(scope, {
            val got = LiveBrowser.picture(ctx, id)
            got to got?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
        }, { problem = "Couldn't load the picture." }) { (b, i) ->
            bytes = b; image = i
            if (i == null) problem = "This picture is gone (kept 7 days)."
        }
    }
    val img = image
    if (img == null) {
        Text(problem.ifEmpty { "Loading the picture…" }, style = Type.small, color = c.muted)
        return
    }
    Image(img, contentDescription = "Screenshot, tap to open in full", contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button) { open = true })
    if (open) Dialog({ open = false }, DialogProperties(usePlatformDefaultWidth = false)) {
        var zoom by remember { mutableFloatStateOf(1f) }
        var move by remember { mutableStateOf(Offset.Zero) }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Image(img, contentDescription = "Screenshot", contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, by, _ ->
                            zoom = (zoom * by).coerceIn(1f, 6f)
                            move = if (zoom == 1f) Offset.Zero else move + pan
                        }
                    }
                    .graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = move.x, translationY = move.y))
            Row(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(Space.l),
                horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                Pill("Save", true) {
                    val b = bytes
                    if (b != null) io(scope, { savePicture(ctx, b) }, {
                        Toast.makeText(ctx, "Not saved: ${it.message}", Toast.LENGTH_LONG).show()
                    }) { Toast.makeText(ctx, "Saved to Pictures/Mochi", Toast.LENGTH_SHORT).show() }
                }
                Pill("Close", false) { open = false }
            }
        }
    }
}

/** Blocking. Into the gallery's Pictures/Mochi (no permission needed for the app's own pictures). */
private fun savePicture(c: Context, png: ByteArray) {
    val row = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "mochi-${System.currentTimeMillis()}.png")
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Mochi")
    }
    val uri = c.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, row)
        ?: throw IllegalStateException("the phone didn't accept the picture")
    try {
        (c.contentResolver.openOutputStream(uri) ?: throw IllegalStateException("the phone didn't accept the picture"))
            .use { it.write(png) }
    } catch (e: Exception) {
        c.contentResolver.delete(uri, null, null)   // no empty picture left behind
        throw e
    }
}
