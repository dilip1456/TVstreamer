package tv.tvstreamer

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The titles of the list Swipe was opened from (kept while the player or a detail page is open, so Back returns to the same card). */
class SwipeDeck(val title: String, val items: List<Item>)

/** Swipe mode: titles you decided on are remembered and never offered again. */
object Swipe {
    var deck: SwipeDeck? = null
    private const val CAP = 20_000

    /** AI content notes, per title key, for this session (asked only when the user taps "Scenes?"). */
    val scenes = androidx.compose.runtime.mutableStateMapOf<String, String>()
    val pending = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun prompt(i: Item): String =
        "Movie or show: \"${i.name}\"" + (i.year.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "") + ".\n" +
        "Does it contain sex scenes or nudity? Answer as a parental guide, from what you know about this title. " +
        "Reply as JSON {\"level\":\"none|mild|moderate|explicit|unknown\",\"summary\":\"two or three plain sentences: what kind of scenes " +
        "(sex, nudity, violence, language) and roughly how prominent, no graphic detail\"}. If you do not know this title, use level unknown and say so."

    /** Blocking (call off the main thread). Returns "Level: summary". */
    fun askScenes(i: Item): String {
        val o = org.json.JSONObject(Gemini.generate(prompt(i)).trim().removePrefix("```json").removeSuffix("```").trim())
        val lv = o.optString("level", "unknown").replaceFirstChar { it.uppercase() }
        return "$lv. " + o.optString("summary").trim()
    }

    fun decided(store: Store): Set<String> = runCatching {
        val a = org.json.JSONArray(store.swipedJson.ifEmpty { "[]" })
        (0 until a.length()).map { a.getString(it) }.toSet()
    }.getOrDefault(emptySet())

    fun mark(store: Store, key: String) {
        val cur = decided(store).toMutableList().also { if (key !in it) it += key }
        store.swipedJson = org.json.JSONArray(cur.takeLast(CAP)).toString()
    }
}

/** Tinder style: right adds the title to My List, left hides it, Play plays it (Back returns here); decided titles are marked. */
@Composable
fun SwipeScreen(repo: Repo, open: (Item) -> Unit, play: (List<Item>, Int) -> Unit, back: () -> Unit) {
    val deck = Swipe.deck
    if (deck == null) { LaunchedEffect(Unit) { back() }; return }
    val isTv = rememberIsTv()
    val scope = rememberCoroutineScope()
    var done by remember { mutableStateOf(Swipe.decided(repo.store)) }
    // Where a right swipe goes: any watchlist, remembered
    var listId by remember { mutableStateOf(repo.store.sort("swipe_list", "").takeIf { id -> repo.watchLists.any { it.id == id } } ?: repo.defaultListId) }
    var listMenu by remember { mutableStateOf(false) }
    val listName = repo.watchLists.firstOrNull { it.id == listId }?.name ?: repo.defaultList().name
    val queue = remember(deck, done, repo.hidden) { deck.items.filter { it.key !in done && "title:${it.key}" !in repo.hidden && !PrivateSeen.seen(repo.store, it) } }
    val top = queue.firstOrNull()
    val offX = remember(top?.key) { Animatable(0f) }
    val playFr = remember { FocusRequester() }
    val scenesOn = repo.showAdult && Gemini.enabled
    // Private mode: the scene note is fetched for the card on top and the next two, before you get to them
    LaunchedEffect(queue.firstOrNull()?.key, scenesOn) {
        if (!scenesOn) return@LaunchedEffect
        for (t in queue.take(3)) {
            if (Swipe.scenes[t.key] != null || !Swipe.pending.add(t.key)) continue
            try {
                Swipe.scenes[t.key] = withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Swipe.askScenes(t) }.getOrElse { "Unknown. Could not check (${it.message.orEmpty().take(60)})" } }
            } finally { Swipe.pending.remove(t.key) }
        }
    }
    BackHandler { back() }
    LaunchedEffect(top?.key) { delay(120); runCatching { playFr.requestFocus() } }

    fun decide(like: Boolean) {
        val t = top ?: return
        scope.launch {
            offX.animateTo(if (like) 1400f else -1400f, androidx.compose.animation.core.tween(160))
            if (like) {
                if (!repo.isInList(listId, t)) repo.addToList(listId, t)
                Notice.show("Added to $listName")
            } else repo.hideTitle(t)
            PrivateAi.remember(repo.store, t.name, like)
            Swipe.mark(repo.store, t.key)
            done = done + t.key
        }
    }
    fun skip() { val t = top ?: return; scope.launch { offX.animateTo(0f); done = done + t.key } }   // decide later: not saved, only leaves this session's deck
    fun playIt() { val t = top ?: return; if (t.isSeries) open(t) else play(listOf(t), 0) }

    if (listMenu) ChoiceDialog("Swipe right adds to", repo.watchLists.map { l ->
        ((if (l.id == listId) "✓  " else "     ") + l.name) to { listId = l.id; repo.store.saveSort("swipe_list", l.id); listMenu = false }
    }, focusKey = "swipe-list", onClose = { listMenu = false })
    Box(Modifier.fillMaxSize().background(Pal.Bg).padding(horizontal = if (isTv) 48.dp else 14.dp, vertical = 16.dp)) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${deck.title}  ·  ${queue.size} left", color = Pal.Dim, fontSize = Ts.HEAD.sp, maxLines = 1, overflow = TextOverflow.Clip)
            Spacer(Modifier.height(8.dp))
            if (top == null) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("You decided on everything here", color = Pal.Text, fontSize = Ts.TITLE.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                        PillButton("Back", { back() }, Modifier.focusRequester(playFr), size = Ts.HEAD, primary = true)
                    }
                }
            } else {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Row(
                        Modifier.widthIn(max = if (isTv) 820.dp else 420.dp).fillMaxHeight()
                            .graphicsLayer { translationX = offX.value; rotationZ = offX.value / 40f }
                            .pointerInput(top.key) {
                                detectHorizontalDragGestures(
                                    onDragEnd = { when { offX.value > 260f -> decide(true); offX.value < -260f -> decide(false); else -> scope.launch { offX.animateTo(0f) } } },
                                    onDragCancel = { scope.launch { offX.animateTo(0f) } }
                                ) { c, dx -> c.consume(); scope.launch { offX.snapTo(offX.value + dx) } }
                            }
                            .clip(RoundedCornerShape(Radii.panel)).background(Pal.Card),
                        horizontalArrangement = Arrangement.spacedBy(if (isTv) 20.dp else 0.dp)
                    ) {
                        if (isTv) Poster(top.img, top.name, Modifier.fillMaxHeight().aspectRatio(2f / 3f), ContentScale.Crop, initialsSize = 40)
                        Column(Modifier.weight(1f).fillMaxHeight().padding(if (isTv) 20.dp else 0.dp)) {
                            if (!isTv) Poster(top.img, top.name, Modifier.fillMaxWidth().weight(1f), ContentScale.Crop, initialsSize = 40)
                            Column(Modifier.padding(if (isTv) 0.dp else 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(top.name, color = Pal.Text, fontSize = Ts.TITLE.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Clip)
                                val q = TitleFilters.qualityOf(top)
                                val meta = listOf(top.year.ifEmpty { top.parsed.year }, top.rating.takeIf { top.ratingNum > 0 }?.let { "★ $it" }, q, top.genre)
                                    .filterNotNull().filter { it.isNotBlank() }.joinToString("   ·   ")
                                if (meta.isNotEmpty()) Text(meta, color = Pal.Dim, fontSize = Ts.SECONDARY.sp, maxLines = 2, overflow = TextOverflow.Clip)
                                if (repo.showAdult) {
                                    val n = Swipe.scenes[top.key]
                                    when {
                                        n != null -> {
                                            Text("Scenes: $n", color = Pal.Text, fontSize = Ts.SECONDARY.sp, maxLines = if (isTv) 6 else 5, overflow = TextOverflow.Clip)
                                            Text("AI note from the title only. It can be wrong.", color = Pal.Dim, fontSize = Ts.CAPTION.sp)
                                        }
                                        !Gemini.enabled -> Text("Add a Gemini key in Settings > AI to see a scene summary here.", color = Pal.Dim, fontSize = Ts.CAPTION.sp)
                                        else -> Text("Checking scenes…", color = Pal.Dim, fontSize = Ts.SECONDARY.sp)
                                    }
                                }
                                if (top.desc.isNotEmpty() && !(repo.showAdult && Swipe.scenes[top.key] != null)) Text(top.desc, color = Pal.Desc, fontSize = Ts.SECONDARY.sp, maxLines = if (isTv) 8 else 4, overflow = TextOverflow.Clip)
                            }
                        }
                    }
                    // Colour hint while dragging
                    val hint = when { offX.value > 60f -> "ADD" to Pal.Accent; offX.value < -60f -> "HIDE" to Pal.Warn; else -> null }
                    hint?.let { (t, col) ->
                        Text(t, color = col, fontSize = 34.sp, fontWeight = FontWeight.Black,
                            modifier = Modifier.align(if (t == "ADD") Alignment.TopStart else Alignment.TopEnd).padding(24.dp))
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    PillButton("✕  Hide", { decide(false) }, size = Ts.HEAD)
                    PillButton("▶  Play", { playIt() }, Modifier.focusRequester(playFr), size = Ts.HEAD, primary = true)
                    PillButton("Later", { skip() }, size = Ts.HEAD)
                    PillButton("＋  $listName", { decide(true) }, size = Ts.HEAD)
                }
                Spacer(Modifier.height(6.dp))
                PillButton("Add to: $listName  (change)", { listMenu = true }, size = Ts.CAPTION)
                if (!isTv) Text("Swipe right to add, left to hide", color = Pal.Dim, fontSize = Ts.CAPTION.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}
