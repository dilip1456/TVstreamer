package tv.tvstreamer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay

/** A floating note that fades away by itself (portal busy, load stopped ...). Never a fixed line on the page. */
object Notice {
    var text by mutableStateOf("")
        private set
    var stamp by mutableIntStateOf(0)
        private set
    fun show(msg: String) { if (msg.isBlank()) return; text = msg.trim(); stamp++ }
    fun clear() { text = "" }
    const val SHOW_MS = 5000L
}

@Composable
fun NoticeHost(modifier: Modifier = Modifier) {
    val t = Notice.text
    val k = Notice.stamp
    LaunchedEffect(k) {
        if (Notice.text.isNotEmpty()) { delay(Notice.SHOW_MS); if (Notice.stamp == k) Notice.clear() }
    }
    AnimatedVisibility(t.isNotEmpty(), modifier = modifier.zIndex(20f),
        enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut()) {
        Box(Modifier.padding(horizontal = 24.dp, vertical = 28.dp).widthIn(max = 560.dp).clip(RoundedCornerShape(14.dp))
            .background(Pal.Surface.copy(alpha = 0.97f)).padding(horizontal = 18.dp, vertical = 12.dp)) {
            Text(t, color = Pal.Text, fontSize = Ts.SECONDARY.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    }
}
