@file:OptIn(ExperimentalFoundationApi::class)
@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package tv.tvstreamer

import androidx.compose.foundation.border

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.TimeUnit

private const val SEEK_MS = 10_000L
private const val HIDE_AFTER_MS = 5_000L

internal val streamHttp: OkHttpClient by lazy {
    Net.portal.newBuilder()
        .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 6 })
        // A dead/offline channel used to hang on connect for the full 15s, per retry attempt, before
        // failing over - several of those in a row is what "keeps circling" looks like. A live server
        // that's actually up answers in well under this; cut it down so a dead one fails fast instead.
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()
}

fun fmt(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return null
}

// FLAG_ALLOW_NON_IDR_KEYFRAMES makes the payload reader treat non-IDR frames as random-access points.
// A handful of budget IPTV encoders never send a true IDR and need that to play at all - but on an
// ordinary, correctly-encoded channel it makes the decoder key off incomplete reference frames, which
// shows up as picture flashing/strobing. So it's reserved for the raw-TS escape hatch (force == 2,
// reached only after normal playback has already failed), not applied to every channel up front.
private const val LIVE_TS_FLAGS = DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
private const val LIVE_TS_FLAGS_FALLBACK = LIVE_TS_FLAGS or DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES

/** Tuned extractors for IPTV live streams: allow non-IDR keyframes, detect access units, and search further for TS sync/PCR. */
internal fun liveExtractorsFactory(): DefaultExtractorsFactory = DefaultExtractorsFactory()
    .setTsExtractorFlags(LIVE_TS_FLAGS)
    .setTsExtractorTimestampSearchBytes(TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES * 4)
    .setConstantBitrateSeekingEnabled(true)

/**
 * Single-extractor MPEG-TS factory: Media3's BundledExtractorsAdapter skips extractor.sniff() when
 * ExtractorsFactory returns exactly 1 extractor, allowing live IPTV TS streams that start mid-packet
 * or have non-aligned initial bytes to lock onto 0x47 sync instead of throwing ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED.
 */
internal fun forcedTsExtractorsFactory(): ExtractorsFactory = ExtractorsFactory {
    arrayOf(
        TsExtractor(
            TsExtractor.MODE_SINGLE_PMT,
            TimestampAdjuster(0),
            DefaultTsPayloadReaderFactory(LIVE_TS_FLAGS_FALLBACK),
            TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES * 4
        )
    )
}

internal fun isHlsUrl(url: String): Boolean {
    val l = url.lowercase(Locale.US)
    return ".m3u8" in l || "extension=m3u8" in l || "type=m3u8" in l || "/hls/" in l
}

/** Give the player a hint when the URL does not end in a recognisable extension (e.g. live.php?...&extension=m3u8). */
internal fun mediaItemFor(url: String, force: Int = 0): MediaItem {
    val l = url.lowercase(Locale.US)
    val mime = when {
        force == 1 -> MimeTypes.APPLICATION_M3U8
        force == 2 -> MimeTypes.VIDEO_MP2T
        isHlsUrl(url) -> MimeTypes.APPLICATION_M3U8
        ".mpd" in l || "extension=mpd" in l -> MimeTypes.APPLICATION_MPD
        else -> null
    }
    return MediaItem.Builder().setUri(url).apply { if (mime != null) setMimeType(mime) }.build()
}

/**
 * Builds the exact MediaSource for live playback:
 * - force == 1 or HLS URL -> explicit HlsMediaSource.Factory (no reflection, TS flags passed into DefaultHlsExtractorFactory)
 * - force == 2 -> explicit ProgressiveMediaSource with 1-element TsExtractor factory (bypasses sniff() for raw/mid-packet MPEG-TS)
 * - otherwise -> DefaultMediaSourceFactory with liveExtractorsFactory()
 */
internal fun liveMediaSource(dsFactory: DataSource.Factory, url: String, force: Int = 0): MediaSource {
    val item = mediaItemFor(url, force)
    return when {
        force == 1 || (force == 0 && isHlsUrl(url)) ->
            HlsMediaSource.Factory(dsFactory)
                .setExtractorFactory(DefaultHlsExtractorFactory(LIVE_TS_FLAGS, true))
                .setAllowChunklessPreparation(true)
                .createMediaSource(item)
        force == 2 ->
            ProgressiveMediaSource.Factory(dsFactory, forcedTsExtractorsFactory())
                .createMediaSource(item)
        else ->
            DefaultMediaSourceFactory(dsFactory, liveExtractorsFactory())
                .createMediaSource(item)
    }
}

private fun friendly(e: PlaybackException): String {
    val cause = e.cause
    val http = (cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
    val base = when {
        http != null -> "Stream server answered HTTP $http" + when (http) {
            401, 403 -> " (not authorised: link expired, MAC not allowed, or too many connections)"
            404 -> " (stream not found / offline)"
            458, 509, 429 -> " (connection limit reached)"
            else -> ""
        }
        cause is UnrecognizedInputFormatException -> "Stream format not recognised"
        e.errorCode in 2000..2999 -> "Network problem reaching the stream server"
        e.errorCode in 3000..3999 -> "Could not read the stream (unsupported or broken format)"
        e.errorCode in 4000..4999 -> "This device cannot decode the stream"
        else -> "Playback failed"
    }
    return "$base\n${e.errorCodeName}${cause?.message?.let { ": " + it.take(160) } ?: ""}"
}

private fun trackLabel(f: androidx.media3.common.Format, n: Int): String {
    val parts = mutableListOf<String>()
    f.label?.takeIf { it.isNotBlank() }?.let { parts += it }
    f.language?.takeIf { it.isNotBlank() && it != "und" }?.let {
        val name = Locale(it).displayLanguage
        if (parts.none { p -> p.equals(name, true) }) parts += name.ifBlank { it }
    }
    if (f.channelCount > 0) parts += when (f.channelCount) { 1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> "${f.channelCount}ch" }
    f.sampleMimeType?.substringAfter("/")?.uppercase()?.let { if (it.length <= 8) parts += it }
    return parts.joinToString(" · ").ifEmpty { "Track $n" }
}

private data class TrackChoice(val label: String, val group: Tracks.Group?, val index: Int, val selected: Boolean)

private fun choices(tracks: Tracks, type: Int): List<TrackChoice> {
    val out = mutableListOf<TrackChoice>()
    for (g in tracks.groups) {
        if (g.type != type) continue
        for (i in 0 until g.length) {
            if (!g.isTrackSupported(i)) continue
            out += TrackChoice(trackLabel(g.getTrackFormat(i), out.size + 1), g, i, g.isTrackSelected(i))
        }
    }
    return out
}

@Composable
fun PlayerScreen(repo: Repo, initial: List<Item>, start: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    DisposableEffect(Unit) { Theme.forceDark = true; onDispose { Theme.forceDark = false } }
    // 1.71: background title indexing pauses while a video is on screen and continues after
    DisposableEffect(Unit) { repo.playing = true; onDispose { repo.playing = false; repo.lib.indexKick() } }
    val isTv = rememberIsTv()
    val phone = AppUi.phoneNav
    var landscape by remember { mutableStateOf(phone && PhonePlayer.startInLandscape(repo.store.phoneStartLandscape)) }
    // The play list can grow: the next season's first episode is appended when an episode ends
    var list by remember { mutableStateOf(initial) }
    var idx by remember { mutableIntStateOf(start.coerceIn(0, (initial.size - 1).coerceAtLeast(0))) }
    var attempt by remember { mutableIntStateOf(0) }
    var autoRetries by remember { mutableIntStateOf(0) }
    // Which link strategy to start from, and which one gave the current URL (see Stalker.link)
    var linkFrom by remember { mutableIntStateOf(0) }
    var linkUsed by remember { mutableIntStateOf(0) }
    // Live streams whose address does not say HLS / TS: play the same link again as HLS, then as plain TS
    var mimeTry by remember { mutableIntStateOf(0) }
    var zapDir by remember { mutableIntStateOf(0) }          // +1 / -1 when the channel was reached by zapping (auto-skip keeps going)
    var skipped by remember { mutableIntStateOf(0) }         // dead channels skipped in a row
    var formatTries by remember { mutableIntStateOf(0) }
    var strategyTries by remember { mutableIntStateOf(0) }
    var lastUrl by remember { mutableStateOf("") }
    // Live TV (1.53): no player controls, only these overlays (see LiveOverlay): info bar, channels (Left), schedule (Right)
    var layer by remember { mutableStateOf(LiveOverlay.Layer.NONE) }
    var infoTick by remember { mutableIntStateOf(0) }
    var jumpBuf by remember { mutableStateOf("") }
    var jumpTick by remember { mutableIntStateOf(0) }
    val panel = layer == LiveOverlay.Layer.CHANNELS || layer == LiveOverlay.Layer.GUIDE
    var err by remember { mutableStateOf("") }
    var resolving by remember { mutableStateOf(true) }
    var buffering by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var playWhenReady by remember { mutableStateOf(true) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var buffered by remember { mutableLongStateOf(0L) }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    var controls by remember { mutableStateOf(initial.getOrNull(start)?.kind != "itv") }   // never for live channels
    var interact by remember { mutableIntStateOf(0) }
    var focusSeekBar by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) } // audio | subs | aspect | menu
    var aspect by remember { mutableStateOf(repo.store.aspect) }
    var barPos by remember { mutableStateOf(BarFit.pos(repo.store.barPos)) }
    // Options that did not fit on the one-line bar: listed first in the ⋮ menu (1.68)
    var barOverflow by remember { mutableStateOf<List<BarAction>>(emptyList()) }
    var flash by remember { mutableStateOf("") }
    var flashTick by remember { mutableIntStateOf(0) }
    // Seeking with the controls bar hidden: a thin progress strip instead of the full title/buttons bar
    var seekFlash by remember { mutableStateOf(false) }
    var seekFlashTick by remember { mutableIntStateOf(0) }
    var zapTick by remember { mutableIntStateOf(0) }
    var favTick by remember { mutableIntStateOf(0) }
    var seekSide by remember { mutableIntStateOf(0) }     // -1 / 1 while the double-tap ripple shows
    var seekTotal by remember { mutableLongStateOf(0L) }
    var seekTick by remember { mutableIntStateOf(0) }
    var fastHold by remember { mutableStateOf(false) }    // press-and-hold 2x speed
    var prevIdx by remember { mutableIntStateOf(-1) }      // for "Back to previous channel"
    var nextEp by remember { mutableStateOf<Item?>(null) } // the episode after the current one (series only)
    var upNextCancelled by remember { mutableStateOf("") }  // item key whose "Next episode" countdown was cancelled
    var seriesKey by remember { mutableStateOf("") }       // show the current episode belongs to (per-series track choices)
    var subSize by remember { mutableStateOf(repo.store.subSize) }
    val autoNext = remember { repo.store.autoNext }
    val scope = rememberCoroutineScope()

    val item = list[idx].let { if (it.kind == "itv") repo.named(it) else it }   // custom channel name
    val cur by rememberUpdatedState(item)
    val live = item.kind == "itv"
    val canSeek = !live && dur > 0

    val rootFr = remember { FocusRequester() }
    val playFr = remember { FocusRequester() }
    val seekFr = remember { FocusRequester() }
    val upNextFr = remember { FocusRequester() }
    val hideShowFr = remember { FocusRequester() }

    val http = remember(repo.store.sourceType) { OkHttpDataSource.Factory(streamHttp).setUserAgent(if (repo.store.sourceType == "xtream") Xtream.PLAYER_UA else UA) }
    val dsFactory = remember(http) { DefaultDataSource.Factory(ctx, http) }
    // Live: the preview in the channel list may already be playing this channel; take its stream over (no second wait)
    val startAt = start.coerceIn(0, (initial.size - 1).coerceAtLeast(0))
    val adopted = remember { initial.getOrNull(startAt)?.takeIf { it.kind == "itv" }?.let { LivePreviewHub.claim(it.key) } }
    var adoptedPending by remember { mutableStateOf(adopted != null) }
    val exo = remember {
        adopted?.exo?.also { x ->
            x.volume = 1f
            x.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            x.setHandleAudioBecomingNoisy(true)
        } ?: run {
        val extractors = liveExtractorsFactory()
        // A quicker first frame: start playback once ~0.8s is buffered (default 2.5s) instead of waiting
        // longer than the picture actually needs; keep the normal rebuffer threshold so a real stall still
        // builds a proper cushion before resuming, and leave min/max buffer at their defaults (unrelated to
        // start latency, and lowering them would make live streams more stutter-prone on a slow connection).
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
                DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                800,
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            ).build()
        ExoPlayer.Builder(ctx, DefaultRenderersFactory(ctx).setEnableDecoderFallback(true))
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(ctx, http), extractors))
            .setLoadControl(loadControl)
            .setSeekBackIncrementMs(SEEK_MS)
            .setSeekForwardIncrementMs(SEEK_MS)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        }
    }

    fun touch() { interact++ }
    fun showInfo() { if (layer == LiveOverlay.Layer.NONE || layer == LiveOverlay.Layer.INFO) layer = LiveOverlay.Layer.INFO; infoTick++ }
    fun showControls(seekBar: Boolean = false) {
        if (live) { controls = false; showInfo(); return }   // live: the info bar instead of the player controls
        focusSeekBar = seekBar; controls = true; touch()
    }
    fun saveNow() {
        val i = cur
        if (i.kind == "vod" && exo.duration > 0 && exo.duration != C.TIME_UNSET) repo.store.saveResume(i, exo.currentPosition, exo.duration)
    }
    // Remember the last episode played for each show (opens the show there next time)
    LaunchedEffect(cur.key) {
        val ep = cur
        nextEp = null
        if (ep.kind == "vod" && ep.isEpisode()) withContext(Dispatchers.IO) {
            repo.store.parentOf(ep)?.let { repo.store.saveLastEp(it.key, ep.key, false); repo.store.saveSort("season_${it.key}", ep.season) }
        }
        // Next episode: the next one in the list when it is the same show, else the show's next (also next season's first)
        if (ep.kind == "vod" && ep.isEpisodeLike()) {
            val at = list.indexOfFirst { it.key == ep.key }
            nextEp = withContext(Dispatchers.IO) {
                runCatching {
                    val parent = repo.store.parentOf(ep)
                    val after = list.getOrNull(at + 1)?.takeIf { it.kind == "vod" && it.isEpisodeLike() }
                    if (after != null && (if (parent != null) repo.store.parentOf(after)?.key == parent.key
                            else Tags.norm(after.parsed.title) == Tags.norm(ep.parsed.title))) return@runCatching after
                    if (parent == null) return@runCatching null
                    if (parent.id.startsWith("grp:")) NextEpisode.after(repo.lib.syntheticEpisodes(parent), ep)
                    else repo.seasons.nextEpisode(parent, ep)
                }.getOrNull()
            }
        }
    }
    fun go(n: Int, keepOverlay: Boolean = false) {
        if (list.size <= 1) return
        zapDir = when (n) { idx + 1 -> 1; idx - 1 -> -1; else -> 0 }
        saveNow()
        val to = (n + list.size) % list.size
        if (to != idx) prevIdx = idx
        idx = to
        autoRetries = 0
        linkFrom = 0
        zapTick++
        if (list[to].kind == "itv") {
            controls = false
            showInfo()
        }
        touch()
    }
    /** Play episode [n] next (inserting it after the current item when it is not in the list yet). */
    fun playEpisode(n: Item, finished: Boolean) {
        val ended = cur
        val at = list.indexOfFirst { it.key == n.key }
        if (at >= 0) go(at) else {
            list = list.take(idx + 1) + n + list.drop(idx + 1)
            go(idx + 1)
        }
        // Finished: drop it from Continue watching (go() saved its position first); the new episode becomes the show's last
        if (finished) repo.store.removeResume(ended.key)
    }
    fun next() { val n = nextEp; if (n != null) playEpisode(n, finished = false) else go(idx + 1) }  // nextEp is only set for episodes
    fun trackParams(): androidx.media3.common.TrackSelectionParameters.Builder = exo.trackSelectionParameters.buildUpon()
    /** Remember an audio / subtitle choice globally and, during a series, for that show. */
    fun rememberTracks(audio: String?, sub: String?) {
        audio?.let { repo.store.audioLang = it }
        sub?.let { repo.store.subLang = it }
        if (seriesKey.isNotEmpty()) repo.store.seriesTracks = TrackPrefs.write(repo.store.seriesTracks, seriesKey, audio, sub)
    }
    val subCache = remember { Subtitles.Cache(java.io.File(ctx.filesDir, "subs"), profile = repo.profile) }
    /** Adds a downloaded / saved subtitle file to the current item, keeping the position. */
    fun attachSub(f: java.io.File, l: String, source: String, select: Boolean) {
        val base = exo.currentMediaItem ?: return
        val sc = MediaItem.SubtitleConfiguration.Builder(android.net.Uri.fromFile(f))
            .setMimeType(OpenSubs.mimeFor(f)).setLanguage(l)
            .setLabel("${OpenSubs.langName(l)} ($source)")
            .setSelectionFlags(if (select) C.SELECTION_FLAG_DEFAULT else 0).build()
        val at = exo.currentPosition
        if (select) exo.trackSelectionParameters = trackParams().clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setPreferredTextLanguage(l).build()
        exo.setMediaItem(base.buildUpon().setSubtitleConfigurations(listOf(sc)).build(), at)
        exo.prepare()
    }
    var autoSubFor by remember { mutableStateOf("") }
    /** Replays / later sessions: re-attach the subtitle picked for this title from the on-device copy (no download). */
    fun autoAttachSaved() {
        val target = cur
        if (target.kind != "vod" || autoSubFor == target.key) return
        autoSubFor = target.key
        if (exo.currentMediaItem?.localConfiguration?.subtitleConfigurations?.isNotEmpty() == true) return
        scope.launch {
            val q0 = runCatching { subtitleQuery(repo, target, "") }.getOrNull() ?: return@launch
            val (l, f) = withContext(Dispatchers.IO) {
                val l = subCache.choice(q0)
                l to l.takeIf { it.isNotEmpty() }?.let { subCache.get(q0.copy(lang = it)) }
            }
            if (f == null || cur.key != target.key) return@launch
            attachSub(f, l, "saved", select = repo.store.subLang != "off")
        }
    }
    fun seekBy(ms: Long, quiet: Boolean = false) {
        if (live) return
        val d = exo.duration
        var t = exo.currentPosition + ms
        if (d > 0 && d != C.TIME_UNSET) t = t.coerceAtMost(d - 1000)
        exo.seekTo(t.coerceAtLeast(0))
        pos = exo.currentPosition
        if (quiet) return
        flash = if (ms > 0) "+${ms / 1000}s" else "−${-ms / 1000}s"
        flashTick++
    }
    // Seeking while the controls bar is hidden: just nudge the thin progress strip, not the whole bar.
    // Already open: leave it open and reset its own hide timer instead of adding a second indicator.
    fun peekSeek() {
        if (controls) { touch(); return }
        seekFlash = true; seekFlashTick++
    }
    LaunchedEffect(seekFlashTick) { if (seekFlash) { delay(1200); seekFlash = false } }
    fun togglePlay() {
        if (exo.playbackState == Player.STATE_ENDED) exo.seekTo(0)
        if (exo.playWhenReady) exo.pause() else exo.play()
        touch()
    }
    fun setAspect(a: String) { aspect = a; repo.store.aspect = a }

    // Remote button actions (Settings > Remote buttons), sent here by the central key handler
    DisposableEffect(Unit) {
        Keys.player = { a ->
            when (a) {
                Act.PLAY_PAUSE -> { togglePlay(); if (!exo.playWhenReady) showControls(); true }
                Act.SEEK_BACK -> { seekBy(-SEEK_MS); if (!live) peekSeek(); true }
                Act.SEEK_FWD -> { seekBy(SEEK_MS); if (!live) peekSeek(); true }
                Act.NEXT -> { next(); true }
                Act.CH_UP -> { go(idx + 1); true }
                Act.PREV, Act.CH_DOWN -> { go(idx - 1); true }
                Act.LAST_CH -> { if (prevIdx in list.indices && prevIdx != idx) go(prevIdx) else { flash = "No previous channel"; flashTick++ }; true }
                Act.CONTROLS -> { showControls(); true }
                Act.ASPECT -> {
                    val next = when (aspect) { "fit" -> "fill"; "fill" -> "zoom"; else -> "fit" }
                    setAspect(next); flash = "Picture: " + next.replaceFirstChar { it.uppercase() }; flashTick++; true
                }
                Act.SUBS -> { dialog = "subs"; true }
                Act.AUDIO -> { dialog = "audio"; true }
                Act.MENU -> { dialog = "menu"; true }
                Act.FAV -> {
                    val i = cur
                    repo.toggleFav(i); favTick++; touch()
                    toast(ctx, repo.favMessage(i))
                    true
                }
                else -> false
            }
        }
        onDispose { Keys.player = null }
    }

    // Phone: portrait lock by default (or landscape if Settings says so). Fullscreen toggles landscape +
    // immersive bars; leaving the player (and Exit / Back) returns to portrait. Fire TV is unchanged.
    DisposableEffect(landscape, phone) {
        val act = ctx.findActivity()
        var ctrl: WindowInsetsControllerCompat? = null
        if (act != null && phone) {
            act.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            if (landscape) {
                ctrl = WindowCompat.getInsetsController(act.window, act.window.decorView).apply {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsetsCompat.Type.systemBars())
                }
            }
        }
        onDispose {
            ctrl?.show(WindowInsetsCompat.Type.systemBars())
            if (act != null && phone) act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }
    fun toggleLandscape() { if (phone) landscape = PhonePlayer.afterToggle(landscape) }

    /**
     * Live playback failed: probe the link (masked into LinkDiag), then, in order: replay as the sniffed format
     * (following redirects, so relative playlist entries resolve), fetch a fresh link (signing in again when the
     * server refused the session), try the next create_link way, and finally show the bottom bar (auto-skip on zap).
     */
    fun liveError(error: PlaybackException) {
        val ch = cur
        val url = lastUrl
        val code0 = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        scope.launch {
            val isXt = repo.store.sourceType == "xtream"
            val p = if (url.isNotEmpty()) withContext(Dispatchers.IO) { if (isXt) repo.xt.probe(url) else repo.api.probe(url) } else null
            if (cur.key != ch.key) return@launch
            val fmt = p?.takeIf { it.error.isEmpty() }?.let { LiveLink.sniff(it.contentType, it.head) }
            val code = code0 ?: p?.http
            val why = LiveLink.classify(code, fmt)
            LinkDiag.update(ch.key) { it.copy(http = code, format = fmt?.name ?: p?.error.orEmpty(), result = "failed: $why · ${error.errorCodeName}") }
            val force = LiveLink.forceFor(fmt)
            val parse = error.cause is UnrecognizedInputFormatException ||
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
            val notStream = fmt == LiveLink.Format.HTML || fmt == LiveLink.Format.JSON || fmt == LiveLink.Format.EMPTY || (code != null && code >= 400)
            val maxTries = if (isXt) repo.xt.linkTries(ch) else repo.api.linkTries(ch)
            val effectiveMime = if (mimeTry > 0) mimeTry else if (isHlsUrl(url)) 1 else 0
            val diag = buildString {
                append(why)
                if (code != null) append(" · HTTP ").append(code)
                p?.contentType?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() }?.let { append(" · ").append(it) }
                if (fmt != null && fmt != LiveLink.Format.UNKNOWN) append(" (").append(fmt.name).append(")")
            }
            when {
                force > 0 && (force != effectiveMime || (p != null && p.finalUrl != url && formatTries == 0)) && formatTries < 2 && p != null -> {
                    formatTries++; mimeTry = force; LinkDiag.learnFormat(ch.key, force)
                    lastUrl = p.finalUrl
                    exo.setMediaSource(liveMediaSource(dsFactory, p.finalUrl, force)); exo.prepare(); exo.playWhenReady = true
                }
                isXt && notStream && strategyTries < maxTries && linkUsed + 1 < maxTries -> {
                    strategyTries++; autoRetries = 0; formatTries = 0; mimeTry = 0; linkFrom = linkUsed + 1; attempt++
                }
                !notStream && parse && url.isNotEmpty() && formatTries < 2 -> {
                    val nextMime = when {
                        effectiveMime == 1 && mimeTry != 2 -> 2
                        mimeTry == 0 -> 2
                        mimeTry == 2 && !isHlsUrl(url) -> 1
                        else -> 0
                    }
                    if (nextMime > 0) {
                        formatTries++; mimeTry = nextMime
                        val target = p?.finalUrl?.ifBlank { url } ?: url
                        exo.setMediaSource(liveMediaSource(dsFactory, target, nextMime)); exo.prepare(); exo.playWhenReady = true
                    } else if (strategyTries < maxTries && linkUsed + 1 < maxTries) {
                        strategyTries++; autoRetries = 0; formatTries = 0; mimeTry = 0; linkFrom = linkUsed + 1; attempt++
                    } else {
                        err = friendly(error) + "\n" + diag
                    }
                }
                isXt && strategyTries < maxTries && linkUsed + 1 < maxTries -> {
                    strategyTries++; autoRetries = 0; formatTries = 0; mimeTry = 0; linkFrom = linkUsed + 1; attempt++
                }
                autoRetries < 2 -> {
                    autoRetries++
                    if (!isXt && LiveLink.needsResign(code, fmt)) withContext(Dispatchers.IO) { repo.api.forceResign() }
                    attempt++
                }
                strategyTries < maxTries && linkUsed + 1 < maxTries -> {
                    strategyTries++; autoRetries = 0; formatTries = 0; mimeTry = 0; linkFrom = linkUsed + 1; attempt++
                }
                else -> err = friendly(error) + "\n" + diag
            }
        }
    }

    // Player events -> state. Errors are shown with Retry instead of failing silently.
    DisposableEffect(Unit) {
        val l = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    exo.seekToDefaultPosition(); exo.prepare(); return
                }
                // Live: find out what the stream server really answered (status, type, first bytes) and pick the retry
                if (cur.kind == "itv") { liveError(error); return }
                val parse = error.cause is UnrecognizedInputFormatException ||
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
                if (cur.kind == "itv" && parse && mimeTry < 2 && lastUrl.isNotEmpty()) {
                    mimeTry++
                    exo.setMediaItem(mediaItemFor(lastUrl, mimeTry)); exo.prepare(); exo.playWhenReady = true
                    return
                }
                // Movies / episodes: when the link itself does not play, try the next way of asking the portal
                if (cur.kind == "vod" && error.errorCode in 2000..3999 && linkUsed + 1 < (if (repo.store.sourceType == "xtream") repo.xt.linkTries(cur) else repo.api.linkTries(cur))) {
                    linkFrom = linkUsed + 1
                    attempt++
                    return
                }
                // Live links often expire or drop: silently fetch a fresh link once or twice first
                if (autoRetries < 2 && (cur.kind == "itv" || error.errorCode in 2000..2999)) {
                    autoRetries++
                    attempt++
                    return
                }
                if (cur.kind == "vod") repo.lib.reportFailure()
                err = friendly(error) + (if (cur.kind == "vod") "\nLink: ${(if (repo.store.sourceType == "xtream") repo.xt.mask(exo.currentMediaItem?.localConfiguration?.uri?.toString() ?: "") else repo.api.mask(exo.currentMediaItem?.localConfiguration?.uri?.toString() ?: "")).take(160)}" else "")
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                if (isPlaying) {
                    autoRetries = 0; skipped = 0; formatTries = 0
                    if (cur.kind == "itv") {
                        if (repo.store.sourceType == "xtream") repo.xt.rememberLiveTry(cur, linkUsed)
                        LinkDiag.update(cur.key) { it.copy(result = "playing" + (if (mimeTry > 0) " (as ${if (mimeTry == 1) "HLS" else "TS"})" else "")) }
                    }
                }
            }
            override fun onPlayWhenReadyChanged(p: Boolean, reason: Int) { playWhenReady = p }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) autoAttachSaved()
                if (state == Player.STATE_ENDED && cur.kind == "vod") {
                    val ended = cur
                    val n = nextEp
                    if (autoNext && n != null && upNextCancelled != ended.key) { playEpisode(n, finished = true); return }
                    repo.store.removeResume(ended.key)
                    if (ended.isEpisode()) kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) { repo.store.parentOf(ended)?.let { repo.store.saveLastEp(it.key, ended.key, true) } }
                    if (autoNext && n == null && !ended.isEpisodeLike() && idx < list.size - 1) go(idx + 1) else showControls()
                }
            }
            override fun onTracksChanged(t: Tracks) { tracks = t }
        }
        if (adopted != null) { playing = exo.isPlaying; playWhenReady = exo.playWhenReady; buffering = exo.playbackState == Player.STATE_BUFFERING; tracks = exo.currentTracks }
        exo.addListener(l)
        onDispose { saveNow(); exo.removeListener(l); exo.release() }
    }

    // Pause when the app goes to the background, resume when it comes back.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        var resume = false
        val obs = LifecycleEventObserver { _, ev ->
            when (ev) {
                Lifecycle.Event.ON_STOP -> { saveNow(); resume = exo.playWhenReady; exo.pause() }
                Lifecycle.Event.ON_START -> if (resume) {
                    if (cur.kind == "itv") exo.seekToDefaultPosition()
                    exo.play()
                }
                else -> {}
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    // Resolve the stream link (fresh create_link each time) and start playback.
    LaunchedEffect(idx, attempt) {
        if (adoptedPending && adopted != null && attempt == 0 && idx == startAt) {
            adoptedPending = false
            err = ""; resolving = false; linkUsed = adopted.used; lastUrl = adopted.url
            repo.markPlayed(item)
            return@LaunchedEffect
        }
        adoptedPending = false
        err = ""
        resolving = true
        formatTries = 0
        mimeTry = if (item.kind == "itv" && linkFrom == 0) LinkDiag.formatOf(item.key) else 0   // a format learned from sniffing this channel
        if (linkFrom == 0) strategyTries = 0
        exo.stop()
        try {
            // Interruptible: zapping on cancels this channel's link requests instead of letting them run in the background
            val (url, used) = (if (linkFrom == 0 && item.kind == "itv") LiveLinkCache.take(item.key) else null)
                ?: kotlinx.coroutines.runInterruptible(Dispatchers.IO) { if (repo.store.sourceType == "xtream") repo.xt.link(item, linkFrom) else repo.api.link(item, linkFrom) }
            linkUsed = used
            if (item.kind == "itv" && repo.store.sourceType == "xtream") {
                LinkDiag.record(item.key, LinkDiag.Attempt(System.currentTimeMillis(), item.name, "xtream", used, repo.xt.linkTries(item), repo.xt.mask(url)))
            }
            // Remembered audio / subtitle choice (the show's own choice wins over the global one)
            seriesKey = withContext(Dispatchers.IO) {
                when {
                    item.isEpisode() -> repo.store.parentOf(item)?.key ?: ""
                    item.kind == "vod" && item.isEpisodeLike() -> "title:" + Tags.norm(item.parsed.title)
                    else -> ""
                }
            }
            val ch = TrackPrefs.resolve(TrackPrefs.Choice(repo.store.audioLang, repo.store.subLang),
                seriesKey.takeIf { it.isNotEmpty() }?.let { TrackPrefs.read(repo.store.seriesTracks, it) })
            exo.trackSelectionParameters = trackParams().clearOverrides()
                .setPreferredAudioLanguage(ch.audio.ifEmpty { null })
                .setPreferredTextLanguage(ch.sub.takeIf { it.isNotEmpty() && it != "off" })
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, ch.sub == "off")
                .build()
            // Headers are read now so a token obtained during link() is included.
            http.setDefaultRequestProperties(repo.streamHeaders())
            lastUrl = url
            if (item.kind == "itv") {
                exo.setMediaSource(liveMediaSource(dsFactory, url, mimeTry))
            } else {
                exo.setMediaItem(mediaItemFor(url, mimeTry))
            }
            exo.prepare()
            if (item.kind == "vod") {
                val (p, d) = repo.store.resumeInfo(item)
                if (p > 5000 && (d <= 0 || p < d * 0.95)) exo.seekTo(p)
            }
            exo.playWhenReady = true
            repo.markPlayed(item)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (item.kind == "vod") repo.lib.reportFailure()
            err = "Could not get a stream link from the portal.\n${e.message ?: ""}".trim()
        } finally {
            resolving = false
        }
    }

    // Live guide while watching: this channel and its neighbours first (zapping shows now / next at once), and this
    // channel's day schedule for the schedule list (Right)
    LaunchedEffect(idx) {
        if (item.kind == "itv") repo.epg.watching(item.id, Epg.neighbours(idx, list.size).mapNotNull { list.getOrNull(it)?.id })
    }

    // Live: a dead channel reached by zapping is skipped (same direction) after a short note; at most 5 in a row
    var skipIn by remember { mutableStateOf(false) }
    LaunchedEffect(err, idx) {
        skipIn = false
        if (item.kind != "itv" || err.isEmpty()) return@LaunchedEffect
        val step = LiveLink.skipStep(zapDir, skipped) ?: return@LaunchedEffect
        skipIn = true
        delay(2_500)
        if (err.isNotEmpty() && dialog == null && !panel) {
            skipped++; skipIn = false
            if (repo.chOn(item)) repo.toggleCh(item)   // dead on this pass through: hide it so browsing doesn't hit it again
            go(idx + step)
        }
    }

    // Browsing a category is almost always sequential: keep the next and previous channel's link
    // warm (a real create_link request for Stalker, free for Xtream) so zapping that direction lands
    // on a cache hit instead of a fresh request - that wait is most of what "keeps circling" looks like.
    LaunchedEffect(idx) {
        if (item.kind != "itv" || list.size <= 1) return@LaunchedEffect
        delay(500)   // let this channel's own link request go first; don't compete with it for the portal/network
        for (step in intArrayOf(1, -1)) {
            val n = list.getOrNull((idx + step + list.size) % list.size) ?: continue
            if (n.kind != "itv" || n.key == item.key || LiveLinkCache.has(n.key)) continue
            launch {
                runCatching {
                    val link = kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                        if (repo.store.sourceType == "xtream") repo.xt.link(n, 0) else repo.api.link(n, 0)
                    }
                    if (link.first.isNotEmpty()) LiveLinkCache.put(n.key, link)
                }
            }
        }
    }

    // Position ticker + periodic resume save.
    var stallLastPos = -1L
    var stallSince = 0L
    LaunchedEffect(Unit) {
        var n = 0
        while (true) {
            delay(500)
            pos = exo.currentPosition
            dur = exo.duration.let { if (it == C.TIME_UNSET || it < 0) 0 else it }
            buffered = exo.bufferedPosition
            if (++n % 20 == 0) saveNow()

            // Live picture-freeze watchdog: some channels never throw a parse error - they just
            // decode one frame and sit on it (a stream missing proper reference/IDR frames).
            // ExoPlayer still reports "playing" there, so the only tell is the position not
            // moving. Treat that the same way a container-parsing error is treated: escalate
            // once to the raw-TS fallback (which allows non-IDR keyframes) and re-prepare.
            if (cur.kind == "itv" && playing && !buffering) {
                if (pos == stallLastPos) {
                    if (stallSince == 0L) stallSince = System.currentTimeMillis()
                    else if (mimeTry < 2 && lastUrl.isNotEmpty() && System.currentTimeMillis() - stallSince > 4_000) {
                        stallSince = 0L
                        mimeTry++
                        exo.setMediaItem(mediaItemFor(lastUrl, mimeTry)); exo.prepare(); exo.playWhenReady = true
                    }
                } else { stallSince = 0L; stallLastPos = pos }
            } else { stallSince = 0L; stallLastPos = pos }
        }
    }

    // Auto-hide controls while playing.
    LaunchedEffect(controls, interact, playing, dialog, err) {
        if (controls && playing && dialog == null && err.isEmpty()) {
            delay(HIDE_AFTER_MS)
            controls = false
        }
    }
    // Sleep timer: pauses and keeps your place when it ends (menu: Off, 30, 60, 90 min)
    var sleepMin by remember { mutableIntStateOf(0) }
    LaunchedEffect(sleepMin) {
        if (sleepMin > 0) {
            delay(sleepMin * 60_000L)
            exo.pause(); saveNow(); sleepMin = 0
            toast(ctx, "Sleep timer ended. Playback paused")
        }
    }
    var infoFocused by remember { mutableStateOf(false) }
    // OK on a live channel opens the info bar with more: group, programme description, what is on next
    var infoMore by remember { mutableStateOf(false) }
    LaunchedEffect(layer, idx) { if (layer == LiveOverlay.Layer.NONE) infoMore = false }
    var hideHold by remember { mutableStateOf(false) }
    LaunchedEffect(layer, infoTick, infoFocused, hideHold, infoMore) {
        if (!repo.selectorMode && layer == LiveOverlay.Layer.INFO && PlayerHide.timeoutWhileFocused(hideHold, infoFocused)) {
            delay(if (infoMore) maxOf(repo.store.infoSecs * 1000L, 8000L) else repo.store.infoSecs * 1000L)
            if (!repo.selectorMode && layer == LiveOverlay.Layer.INFO && PlayerHide.timeoutWhileFocused(hideHold, infoFocused)) {
                layer = LiveOverlay.Layer.NONE
                hideHold = false
            }
        }
    }
    LaunchedEffect(flashTick) { if (flash.isNotEmpty()) { delay(700); flash = "" } }
    LaunchedEffect(jumpTick, jumpBuf) {
        if (jumpBuf.isEmpty()) return@LaunchedEffect
        delay(ChannelJump.TIMEOUT_MS)
        val rows = list.map { LiveModes.Row(it, true) }
        val hit = ChannelJump.find(jumpBuf, rows, rows)
        jumpBuf = ""
        if (hit != null) {
            val at = list.indexOfFirst { it.key == hit.key }
            if (at >= 0 && at != idx) go(at)
        }
    }

    // Channel selector mode: the channel strip never goes away
    LaunchedEffect(repo.selectorMode, layer, err, dialog) {
        if (live && repo.selectorMode && layer == LiveOverlay.Layer.NONE && err.isEmpty() && dialog == null) layer = LiveOverlay.Layer.INFO
    }
    // Move focus to the right place whenever the overlay changes.
    LaunchedEffect(controls, err, dialog, panel, layer, infoTick, idx) {
        delay(60)
        runCatching {
            when {
                dialog != null || panel -> {}
                live && layer == LiveOverlay.Layer.INFO && err.isEmpty() -> if (repo.selectorMode) hideShowFr.requestFocus() else rootFr.requestFocus()
                err.isNotEmpty() && !controls -> rootFr.requestFocus()   // the error is a quiet bar: keep zapping
                controls -> if (focusSeekBar && canSeek) seekFr.requestFocus() else playFr.requestFocus()
                else -> rootFr.requestFocus()
            }
        }
    }

    // "Next episode in 10 s" near the end of an episode (Settings > Play next episode automatically)
    val upNextIn = if (autoNext && !live && nextEp != null && upNextCancelled != item.key && err.isEmpty() && !resolving)
        NextEpisode.countdown(pos, dur) else null
    val showUpNext = upNextIn != null && dialog == null
    LaunchedEffect(showUpNext) {
        if (showUpNext) { controls = false; delay(80); runCatching { upNextFr.requestFocus() } }
        else { delay(60); runCatching { if (dialog == null && !panel && !controls) rootFr.requestFocus() } }
    }

    // Back: a visible overlay (controls, pickers, channel list, info bar, Up next) hides first and playback
    // continues. With nothing open, the first Back shows a short hint; a second Back within 2 s leaves the
    // player and returns to the screen it was opened from (not the main menu). Menus / pickers / side panels
    // still close themselves via PopupFrame. A held Back is not treated as a double press. Elsewhere in the
    // app, Back walks up one level and asks before exit.
    var exitArmedAt by remember { mutableLongStateOf(0L) }
    var exitHint by remember { mutableStateOf(false) }
    fun onPlayerBack(repeat: Boolean = false) {
        val overlay = PlayerBack.overlayOpen(
            controls = controls && !live,
            dialog = dialog != null,
            panel = panel,
            info = live && layer != LiveOverlay.Layer.NONE,
            upNext = showUpNext,
        )
        // Live TV: one Back goes straight to the channel list (the info bar is not a dialog to dismiss first)
        val r = if (live && dialog == null && !panel && !repeat) PlayerBack.Result(PlayerBack.Action.EXIT, 0L)
                else PlayerBack.press(android.os.SystemClock.elapsedRealtime(), overlay, exitArmedAt, repeat, confirmExit = false)
        exitArmedAt = r.armedAt
        when (r.action) {
            PlayerBack.Action.HIDE_OVERLAY -> {
                dialog = null
                controls = false
                if (layer != LiveOverlay.Layer.NONE) layer = LiveOverlay.Layer.NONE
                if (showUpNext) upNextCancelled = item.key
                exitHint = false
                touch()
            }
            PlayerBack.Action.HINT -> exitHint = true
            PlayerBack.Action.EXIT -> { exitHint = false; onBack() }
            PlayerBack.Action.IGNORE -> {}
        }
    }
    LaunchedEffect(exitArmedAt) {
        if (exitArmedAt > 0L) {
            delay(PlayerBack.EXIT_WINDOW_MS)
            if (exitArmedAt > 0L) exitHint = false
        }
    }
    var backExpectUp by remember { mutableStateOf(false) }
    var backFromKey by remember { mutableStateOf(false) }
    BackHandler(!Popups.any) {
        if (backFromKey) { backFromKey = false; return@BackHandler }
        onPlayerBack()
    }
    fun goBack() { onPlayerBack() }

    // Keys that are swallowed on KeyDown also have their KeyUp swallowed,
    // so the button that receives focus does not get a stray click.
    val swallowUp = remember { mutableSetOf<Key>() }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(rootFr)
            .onFocusChanged { if (it.isFocused) Popups.focused(rootFr) }
            .focusable()
            .onPreviewKeyEvent { e ->
                if ((e.key == Key.Back || e.key == Key.Escape) && !Popups.any) {
                    if (jumpBuf.isNotEmpty()) {
                        val d = OverlayBack.onKey(
                            isDown = e.type == KeyEventType.KeyDown,
                            isUp = e.type == KeyEventType.KeyUp,
                            repeat = e.nativeKeyEvent.repeatCount > 0,
                            expectUp = backExpectUp,
                        )
                        backExpectUp = d.expectUp
                        if (d.close) jumpBuf = ""
                        return@onPreviewKeyEvent d.consume
                    }
                    val d = OverlayBack.onKey(
                        isDown = e.type == KeyEventType.KeyDown,
                        isUp = e.type == KeyEventType.KeyUp,
                        repeat = e.nativeKeyEvent.repeatCount > 0,
                        expectUp = backExpectUp,
                    )
                    backExpectUp = d.expectUp
                    if (d.close) { backFromKey = true; onPlayerBack(repeat = e.nativeKeyEvent.repeatCount > 0) }
                    return@onPreviewKeyEvent d.consume
                }
                if (e.type == KeyEventType.KeyUp) return@onPreviewKeyEvent swallowUp.remove(e.key)
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val k = e.key
                // Media / channel keys work at any time
                val handled = when (k) {
                    Key.MediaPlayPause -> { togglePlay(); true }
                    Key.MediaPlay -> { exo.play(); touch(); true }
                    Key.MediaPause -> { exo.pause(); showControls(); true }
                    Key.MediaFastForward -> { seekBy(SEEK_MS); if (!live) peekSeek(); true }
                    Key.MediaRewind -> { seekBy(-SEEK_MS); if (!live) peekSeek(); true }
                    Key.MediaNext -> { next(); true }
                    Key.ChannelUp -> { go(idx + 1); true }
                    Key.MediaPrevious, Key.ChannelDown -> { go(idx - 1); true }
                    else -> false
                }
                if (handled) { swallowUp += k; return@onPreviewKeyEvent true }
                if (dialog != null || panel || showUpNext || Popups.any) { touch(); return@onPreviewKeyEvent false }
                // Live: number keys jump to that channel and close the overlay
                if (live) {
                    val digit = ChannelJump.digitOfCode(k.keyCode, k.toString())
                    if (digit != null) {
                        jumpBuf = ChannelJump.append(jumpBuf, digit)
                        jumpTick++
                        swallowUp += k
                        return@onPreviewKeyEvent true
                    }
                }
                // Live: no player controls. Up / Down zap at once (also with the info bar or the error bar showing),
                // OK shows the info bar (or retries a failed link), Left the category's channels, Right the schedule.
                if (live) {
                    val pad = when (k) {
                        Key.DirectionUp -> LiveOverlay.Pad.UP
                        Key.DirectionDown -> LiveOverlay.Pad.DOWN
                        Key.DirectionLeft -> LiveOverlay.Pad.LEFT
                        Key.DirectionRight -> LiveOverlay.Pad.RIGHT
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> LiveOverlay.Pad.OK
                        Key.Menu -> LiveOverlay.Pad.MENU
                        else -> null
                    } ?: return@onPreviewKeyEvent false
                    // Info-bar actions (Hide/Show, Channels, …) take a single OK; Left / Right move focus between them
                    if (repo.selectorMode && layer == LiveOverlay.Layer.INFO && err.isEmpty() &&
                        (pad == LiveOverlay.Pad.OK || pad == LiveOverlay.Pad.LEFT || pad == LiveOverlay.Pad.RIGHT)) {
                        return@onPreviewKeyEvent false
                    }
                    val (nl, fx) = LiveOverlay.press(layer, pad, hasError = err.isNotEmpty(), channels = list.size)
                    layer = nl
                    infoMore = pad == LiveOverlay.Pad.OK && err.isEmpty() && nl == LiveOverlay.Layer.INFO
                    when (fx) {
                        is LiveOverlay.Effect.Zap -> go(idx + fx.step)
                        LiveOverlay.Effect.Retry -> { autoRetries = 0; linkFrom = 0; attempt++ }
                        LiveOverlay.Effect.Menu -> dialog = "menu"
                        else -> {}
                    }
                    if (nl == LiveOverlay.Layer.INFO) infoTick++
                    swallowUp += k; return@onPreviewKeyEvent true
                }
                if (controls) { touch(); return@onPreviewKeyEvent false }
                // Controls hidden: remote shortcuts
                val used = when (k) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        if (err.isNotEmpty()) { autoRetries = 0; linkFrom = 0; attempt++ } else showControls(); true
                    }
                    Key.DirectionLeft -> { seekBy(-SEEK_MS); peekSeek(); true }
                    Key.DirectionRight -> { seekBy(SEEK_MS); peekSeek(); true }
                    Key.DirectionUp, Key.DirectionDown -> {
                        when (PlayerPad.hiddenVertical(live, up = k == Key.DirectionUp)) {
                            PlayerPad.Action.ZAP_UP -> go(idx + 1)
                            PlayerPad.Action.ZAP_DOWN -> go(idx - 1)
                            PlayerPad.Action.SHOW_CONTROLS -> showControls()
                        }
                        true
                    }
                    Key.Menu -> { dialog = "menu"; true }
                    else -> false
                }
                if (used) swallowUp += k
                used
            }
    ) {
        AndroidView(
            factory = {
                PlayerView(it).apply {
                    useController = false
                    keepScreenOn = true
                    isFocusable = false
                    isFocusableInTouchMode = false
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    setKeepContentOnPlayerReset(false)
                    player = exo
                }
            },
            update = { v ->
                v.subtitleView?.apply {
                    setFractionalTextSize(TrackPrefs.subFraction(subSize))
                    setStyle(androidx.media3.ui.CaptionStyleCompat(android.graphics.Color.WHITE, android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT, androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE, android.graphics.Color.BLACK, null))
                    setBottomPaddingFraction(if (controls) 0.22f else 0.06f)
                }
                v.resizeMode = when (aspect) {
                    "fill" -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                    "zoom" -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
            },
            onRelease = { it.player = null },
            modifier = Modifier.fillMaxSize()
        )

        // Touch gestures (under the controls, so buttons still get their taps). Standard player behaviour:
        //  single tap = show / hide controls (never seeks)
        //  double tap left / right half = -10 s / +10 s (movies, episodes); repeated double taps add up
        //  press and hold = 2x speed while held (movies, episodes); live: hold = menu
        //  swipe up / down = next / previous channel (live only)
        val gestureScope = rememberCoroutineScope()
        var drag by remember { mutableFloatStateOf(0f) }
        Box(
            Modifier.fillMaxSize()
                .then(if (live) Modifier.pointerInput(list.size) {
                    detectVerticalDragGestures(
                        onDragEnd = {
                            if (drag < -100) go(idx + 1) else if (drag > 100) go(idx - 1)
                            drag = 0f
                        },
                        onDragCancel = { drag = 0f },
                        onVerticalDrag = { _, d -> drag += d }
                    )
                } else Modifier)
                .pointerInput(live) {
                    if (live) {
                        detectTapGestures(
                            onTap = { layer = if (layer == LiveOverlay.Layer.INFO) LiveOverlay.Layer.NONE else { infoTick++; LiveOverlay.Layer.INFO } },
                            onLongPress = { dialog = "menu" }
                        )
                    } else {
                        detectTapGestures(
                            onPress = {
                                val hold = gestureScope.launch {
                                    delay(viewConfiguration.longPressTimeoutMillis)
                                    if (exo.isPlaying) { exo.setPlaybackSpeed(2f); fastHold = true }
                                }
                                tryAwaitRelease()
                                hold.cancel()
                                if (fastHold) { exo.setPlaybackSpeed(1f); fastHold = false }
                            },
                            onLongPress = { },
                            onTap = { if (controls) controls = false else showControls() },
                            onDoubleTap = { o ->
                                val side = if (o.x < size.width / 2f) -1 else 1
                                seekTotal = if (side == seekSide) seekTotal + SEEK_MS else SEEK_MS
                                seekSide = side
                                seekBy(side * SEEK_MS, quiet = true)
                                seekTick++
                                if (controls) touch()
                            }
                        )
                    }
                }
        )
        // Double-tap ripple on the side that was tapped, with the running total ("+30s")
        LaunchedEffect(seekTick) { if (seekTick > 0) { delay(900); seekSide = 0; seekTotal = 0L } }
        if (seekSide != 0) {
            val left = seekSide < 0
            Box(
                Modifier.align(if (left) Alignment.CenterStart else Alignment.CenterEnd)
                    .fillMaxHeight().fillMaxWidth(0.38f)
                    .background(
                        Color(0x33FFFFFF),
                        if (left) RoundedCornerShape(topEndPercent = 50, bottomEndPercent = 50)
                        else RoundedCornerShape(topStartPercent = 50, bottomStartPercent = 50)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(if (left) "«  −${seekTotal / 1000}s" else "+${seekTotal / 1000}s  »",
                    color = Color.White, fontSize = Ts.TITLE.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (fastHold) {
            Text("2×  ▶▶", color = Color.White, fontSize = Ts.ROW.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 24.dp)
                    .background(Color(0x99000000), RoundedCornerShape(20.dp)).padding(horizontal = 16.dp, vertical = 6.dp))
        }

        if ((resolving || buffering) && err.isEmpty()) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(56.dp), color = Pal.Accent)
        }
        if (flash.isNotEmpty()) {
            Text(flash, color = Color.White, fontSize = Ts.DISPLAY.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.Center).background(Color(0x99000000), RoundedCornerShape(Radii.row)).padding(horizontal = 20.dp, vertical = 10.dp))
        }
        if (exitHint) {
            Text(PlayerBack.HINT, color = Color.White, fontSize = Ts.HEAD.sp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp)
                    .background(Color(0xCC000000), RoundedCornerShape(20.dp)).padding(horizontal = 18.dp, vertical = 10.dp))
        }

        // Channel / episode banner after zapping, even when controls are hidden.
        var showZap by remember { mutableStateOf(false) }
        LaunchedEffect(zapTick) { if (zapTick > 0) { showZap = true; delay(3500); showZap = false } }
        if (showZap && !controls && !live) {
            Column(Modifier.align(Alignment.TopStart).padding(24.dp).background(Color(0xCC000000), RoundedCornerShape(Radii.row)).padding(14.dp)) {
                Text((if (live && item.num > 0) "${item.num}  " else "") + (if (live) ChannelTitle.pretty(item.name) else item.name), color = Color.White, fontSize = Ts.TITLE.sp, fontWeight = FontWeight.SemiBold)
                if (list.size > 1) Text("${idx + 1} / ${list.size}", color = Pal.Dim, fontSize = Ts.HEAD.sp)
                if (live) NowNext(repo, item, Modifier.widthIn(max = 420.dp))
            }
        }

        if (live && jumpBuf.isNotEmpty()) {
            Box(Modifier.align(Alignment.TopCenter).padding(top = 28.dp)
                .background(Color(0xCC000000), RoundedCornerShape(Radii.row)).padding(horizontal = 22.dp, vertical = 10.dp)) {
                Text(jumpBuf, color = Color.White, fontSize = Ts.DISPLAY.sp, fontWeight = FontWeight.Bold)
            }
        }
        // Live: the floating info bar (now with progress, next), never the player controls
        androidx.compose.animation.AnimatedVisibility(
            visible = live && layer == LiveOverlay.Layer.INFO && err.isEmpty() && dialog == null,
            enter = androidx.compose.animation.fadeIn(Motion.spec()) + androidx.compose.animation.slideInVertically(Motion.spec()) { it / 3 },
            exit = androidx.compose.animation.fadeOut(Motion.spec()),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            LiveInfoBar(repo, item, idx, list.size, isTv, more = infoMore,
                modifier = Modifier.onFocusChanged { infoFocused = it.hasFocus },
                actions = if (!repo.selectorMode) null else {{
                    // 1.68: one line of Netflix-style buttons, the vertical ⋮ last (no "More"); Hide / Show is the eye
                    val shown = repo.chOn(item)
                    OptionsBar(buildList {
                        add(BarAction("eye", if (shown) Ic.Eye else Ic.EyeOff, if (shown) "Hide" else "Show", {
                            if (shown) {
                                val hop = PlayerHide.afterHide(list, idx)
                                repo.toggleCh(item)
                                toast(ctx, "Hidden")
                                hideHold = true
                                if (hop != null) {
                                    list = hop.first
                                    val to = hop.second
                                    saveNow()
                                    if (to != idx) prevIdx = idx
                                    // The next channel takes the same index: restart playback, or the hidden one keeps playing
                                    val sameIdx = to == idx
                                    idx = to
                                    if (sameIdx) attempt++
                                    autoRetries = 0
                                    linkFrom = 0
                                    zapTick++
                                    controls = false
                                    layer = LiveOverlay.Layer.INFO
                                }
                                infoTick++
                            } else {
                                repo.toggleCh(item)
                                toast(ctx, "Shown")
                                if (repo.selectorMode) go(idx + 1)
                                infoTick++
                            }
                        }, hideShowFr, active = !shown))
                        add(BarAction("channels", Ic.Channels, "Channels", { layer = LiveOverlay.Layer.CHANNELS }))
                        add(BarAction("guide", Ic.Guide, "Schedule", { layer = LiveOverlay.Layer.GUIDE }))
                        if (phone) add(BarAction("fs", if (landscape) Ic.FullscreenExit else Ic.Fullscreen, if (landscape) "Portrait" else "Fullscreen", { toggleLandscape() }))
                    }, onMore = { dialog = "menu" }, onOverflow = { barOverflow = it }, large = isTv || landscape)
                }})
        }
        // The selector badge stays on screen even when the info bar is away
        if (live && repo.selectorMode) Text("Channel selector mode", color = Pal.OnFocusPill, fontSize = Ts.CAPTION.sp,
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 16.dp).clip(RoundedCornerShape(50)).background(Pal.Accent).padding(horizontal = 12.dp, vertical = 4.dp))
        // Phone portrait: Back (and Fullscreen when the auto-hiding chrome is away) stay on screen.
        // Landscape and TV keep the existing chrome that can hide.
        if (phone && !landscape) {
            val showFs = dialog == null && !panel && !controls && err.isEmpty() && !(live && layer == LiveOverlay.Layer.INFO)
            Row(
                Modifier.align(Alignment.TopStart).fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CtrlButton(Ic.Back, "Back", { goBack() }, compact = true)
                Spacer(Modifier.weight(1f))
                if (showFs) CtrlButton(Ic.Fullscreen, "Fullscreen", { toggleLandscape() }, compact = true)
            }
        }
        if (controls && !live) {
            key(favTick) {
                Controls(
                    item = item, live = live, list = list, idx = idx, playing = playWhenReady, pos = pos, dur = dur,
                    buffered = buffered, canSeek = canSeek, isFav = repo.isFav(item), aspect = aspect, barPos = if (isTv) "bottom" else barPos, isTv = isTv,
                    hasNext = list.size > 1 || (!live && nextEp != null),
                    hasAudio = choices(tracks, C.TRACK_TYPE_AUDIO).size > 1, hasSubs = choices(tracks, C.TRACK_TYPE_TEXT).isNotEmpty(),
                    playFr = playFr, seekFr = seekFr,
                    onPlay = { togglePlay() }, onSeekBy = { seekBy(it); touch() },
                    onSeekTo = { exo.seekTo(it); pos = it; touch() },
                    onPrev = { go(idx - 1) }, onNext = { next() },
                    onFav = { repo.toggleFav(item); favTick++; touch() },
                    onDialog = { dialog = it },
                    onAspect = { setAspect(when (aspect) { "fit" -> "fill"; "fill" -> "zoom"; else -> "fit" }); touch() },
                    onMove = { barPos = BarFit.nextPos(barPos); repo.store.barPos = barPos; touch() },
                    onOverflow = { barOverflow = it },
                    onTouch = { touch() },
                    landscape = landscape,
                    onFullscreen = if (phone) ({ toggleLandscape(); touch() }) else null,
                    compact = phone && !landscape,
                    startGuard = if (phone && !landscape) 48.dp else 0.dp
                )
            }
        }
        // Seeking with the bar hidden: just a narrow, semi-transparent progress strip near the bottom -
        // no title, no buttons, nothing to read, so it never competes with what is playing.
        if (seekFlash && !controls && !live) {
            val frac = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .padding(horizontal = if (isTv) 64.dp else 24.dp, vertical = if (isTv) 28.dp else 18.dp)
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.22f))
            ) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(frac).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.85f)))
            }
        }

        if (showUpNext) {
            val n = nextEp
            Column(
                Modifier.align(Alignment.BottomEnd).padding(if (isTv) 40.dp else 20.dp).widthIn(max = 420.dp)
                    .background(Color(0xEE0E1C2C), RoundedCornerShape(14.dp)).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Next episode in ${upNextIn}s", color = Color.White, fontSize = Ts.TITLE.sp, fontWeight = FontWeight.SemiBold)
                if (n != null) Text(listOf(n.season, n.name).filter { it.isNotBlank() }.joinToString(" · "), color = Pal.Dim, fontSize = Ts.HEAD.sp,
                    maxLines = 2, overflow = TextOverflow.Clip)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton("Play now", { nextEp?.let { playEpisode(it, finished = true) } }, Modifier.focusRequester(upNextFr), primary = true, icon = Ic.Play)
                    PillButton("Cancel", { upNextCancelled = item.key; touch() })
                }
            }
        }

        // Link / playback failure: a small bar at the bottom, never a blocking popup. Up / Down keep zapping, OK retries.
        if (err.isNotEmpty() && !controls) {
            Row(
                Modifier.align(Alignment.BottomCenter).padding(bottom = if (isTv) 36.dp else 20.dp, start = 16.dp, end = 16.dp)
                    .widthIn(max = 720.dp).background(Color(0xE60E1C2C), RoundedCornerShape(Radii.row))
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    FitText("Can't play ${if (live) ChannelTitle.pretty(item.name) else item.name}", color = Color.White, fontSize = Ts.ROW.sp,
                        fontWeight = FontWeight.SemiBold)
                    FitText(if (skipIn) "Not working · skipping to the next channel…" else
                        err.lineSequence().firstOrNull().orEmpty() + if (isTv) (if (live && list.size > 1) "  ·  OK retry  ·  ▲▼ other channel" else "  ·  OK retry") else "",
                        color = Pal.Dim, fontSize = Ts.CAPTION.sp)
                }
                if (!isTv) {
                    PillButton("Retry", { autoRetries = 0; linkFrom = 0; attempt++ }, size = Ts.SECONDARY)
                    if (list.size > 1) PillButton("Next", { go(idx + 1) }, size = Ts.SECONDARY)
                }
            }
        }

        if (live && layer == LiveOverlay.Layer.CHANNELS) {
            // Same sections as the Live TV list behind (e.g. "Sports › Cricket"), not the portal's language groups (1.55)
            val (ix, at, secTitle) = remember(list, idx) { LiveOverlay.sectionList(repo.liveSpans, repo.liveSpanKeys, idx, list) }
            val catName = secTitle.ifBlank { repo.liveCats.firstOrNull { it.id == item.cat }?.title?.let { LiveKind.sectionLabel(it) }.orEmpty() }
            ChannelPanel(repo, ix.map { list[it] }, at, title = catName.ifBlank { "Channels" },
                onPlay = { n -> layer = LiveOverlay.Layer.NONE; ix.getOrNull(n)?.let { if (it != idx) go(it) } }) { layer = LiveOverlay.Layer.NONE }
        }
        if (live && layer == LiveOverlay.Layer.GUIDE) GuidePanel(repo, item) { layer = LiveOverlay.Layer.NONE }

        dialog?.let { d ->
            val opts: List<Pair<String, () -> Unit>> = when (d) {
                "audio" -> {
                  // An untagged stream shows "Track 1": give it the language of the title being played
                  val ownLang = repo.lib.itemLang(item).takeIf { it != Tags.OTHER && it.isNotBlank() }
                  // Other versions of the same title (other languages, other quality): flip between them from here
                  val versions = if (item.kind == "vod" && !item.isEpisode()) remember(item.key) { runCatching { repo.lib.versionsOf(item).filter { it.key != item.key } }.getOrDefault(emptyList()) } else emptyList()
                  val vopts: List<Pair<String, () -> Unit>> = versions.map { v ->
                    val vl = repo.lib.itemLang(v).takeIf { it != Tags.OTHER && it.isNotBlank() } ?: "Other version"
                    val q = v.parsed.quality.takeIf { it.isNotBlank() }
                    ("↻ " + listOfNotNull(vl, q).joinToString(" · ")) to {
                        dialog = null
                        saveNow()
                        // the other version starts at the same time
                        if (exo.duration > 0 && exo.duration != C.TIME_UNSET) repo.store.saveResume(v, exo.currentPosition, exo.duration)
                        list = list.mapIndexed { i, x -> if (i == idx) v else x }
                        autoRetries = 0; linkFrom = 0; attempt++
                    }
                  }
                  (choices(tracks, C.TRACK_TYPE_AUDIO).map { c ->
                    val lbl = if (c.label.startsWith("Track ") && ownLang != null) "$ownLang (${c.label})" else c.label
                    ((if (c.selected) "✓ " else "    ") + lbl) to {
                        exo.trackSelectionParameters = trackParams()
                            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                            .setOverrideForType(TrackSelectionOverride(c.group!!.mediaTrackGroup, c.index)).build()
                        c.group.getTrackFormat(c.index).language?.takeIf { it.isNotBlank() && it != "und" }?.let { rememberTracks(it, null) }
                        dialog = null
                    }
                  } + vopts).ifEmpty { listOf("No Other Audio Tracks" to { dialog = null }) }
                }
                "subs" -> {
                    val off = exo.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT) ||
                        choices(tracks, C.TRACK_TYPE_TEXT).none { it.selected }
                    listOf(((if (off) "✓ " else "    ") + "Off") to {
                        exo.trackSelectionParameters = trackParams()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                        rememberTracks(null, "off")
                        dialog = null
                    }) + choices(tracks, C.TRACK_TYPE_TEXT).map { c ->
                        ((if (c.selected && !off) "✓ " else "    ") + c.label) to {
                            exo.trackSelectionParameters = trackParams()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .setOverrideForType(TrackSelectionOverride(c.group!!.mediaTrackGroup, c.index)).build()
                            c.group.getTrackFormat(c.index).language?.takeIf { it.isNotBlank() && it != "und" }?.let { rememberTracks(null, it) }
                            dialog = null
                        }
                    } + listOfNotNull(
                        (if (live) null else "    Download Subtitles…" to { dialog = "subdl" }),
                        "    Text Size: ${subSize.replaceFirstChar { it.uppercase() }}" to {
                            subSize = TrackPrefs.SIZES[(TrackPrefs.SIZES.indexOf(subSize) + 1) % TrackPrefs.SIZES.size]
                            repo.store.subSize = subSize
                        }
                    )
                }
                "subdl" -> {
                    val pref = repo.store.subLang.takeIf { it.isNotEmpty() && it != "off" }?.let { TrackPrefs.norm(it) }
                    val langs = (listOfNotNull(pref, Locale.getDefault().language.takeIf { it.length == 2 }, "en") + OpenSubs.LANGS).distinct()
                    langs.map { l ->
                        OpenSubs.langName(l) to {
                            dialog = null
                            val target = item
                            flash = "Searching subtitles…"; flashTick++
                            scope.launch {
                                try {
                                    val q = subtitleQuery(repo, target, l)
                                    val got = Subtitles.fetch(repo.store, subCache, q) { m -> flash = m; flashTick++ }
                                    subCache.remember(q, l)
                                    if (cur.key != target.key) return@launch
                                    attachSub(got.file, l, got.source, select = true)
                                    rememberTracks(null, l)
                                    flash = "${OpenSubs.langName(l)} subtitles added" + if (got.cached) " (saved copy)" else " (${got.source})"; flashTick++
                                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                                    toast(ctx, e.message ?: "Could not download subtitles")
                                }
                            }
                        }
                    }
                }
                "aspect" -> listOf("fit" to "Fit Whole Picture", "fill" to "Stretch to Fill Screen", "zoom" to "Zoom and Crop Edges").map { (k, t) ->
                    ((if (aspect == k) "✓ " else "    ") + t) to { setAspect(k); dialog = null }
                }
                else -> buildList {
                    if (live) add("Channel selector mode: " + (if (repo.selectorMode) "On" else "Off") to { repo.setSelector(!repo.selectorMode); dialog = null })
                    // Bar options that had no room on the one-line bar come first (Fullscreen is already listed below)
                    barOverflow.filter { it.key != "fs" && it.key != "move" && !(live && (it.key == "audio" || it.key == "subs" || it.key == "retry")) }.forEach { a -> add(a.label to { dialog = null; a.onClick() }) }
                    if (!live) add((if (repo.isFav(item)) WatchLists.REMOVE else WatchLists.ADD) to { repo.toggleFav(item); favTick++; dialog = null })
                    if (!live) add("Audio Track" to { dialog = "audio" })
                    if (!live) add("Subtitles" to { dialog = "subs" })
                    add("Picture Size" to { dialog = "aspect" })
                    add("Load more titles in background" to { toast(ctx, repo.loadMoreInBackground()); dialog = null })
                    add("Sleep timer: " + (if (sleepMin == 0) "Off" else "$sleepMin min") to {
                        sleepMin = when (sleepMin) { 0 -> 30; 30 -> 60; 60 -> 90; else -> 0 }
                        toast(ctx, if (sleepMin == 0) "Sleep timer off" else "Sleep timer: $sleepMin min")
                        dialog = null
                    })
                    if (phone && !live) add((if (landscape) "Exit Fullscreen" else "Fullscreen") to { toggleLandscape(); dialog = null })
                    if (!isTv && !live) add("Move Options Bar: $barPos" to { barPos = BarFit.nextPos(barPos); repo.store.barPos = barPos; dialog = null })
                    if (!live) add("Reload Stream" to { autoRetries = 0; linkFrom = 0; attempt++; dialog = null })
                    if (err.isNotEmpty() && !live) add("Stream Details" to { dialog = "details" })   // live: the stream log lives in Settings
                }
            }
            val title = when (d) { "audio" -> "Audio"; "subs" -> "Subtitles"; "subdl" -> "Download subtitles: language"; "aspect" -> "Picture"; else -> item.name }
            when {
                d == "details" -> InfoDialog("Stream details", (if (err.isNotEmpty()) err + "\n\n" else "") +
                    (if (live) LinkDiag.of(item.key)?.line()?.let { it + "\n\n" }.orEmpty() else "") + repo.debugLog()) { dialog = null }
                // Live: the shared channel menu (play, hide, modes, rename, guide …) with the player entries below it
                live && d !in setOf("audio", "subs", "subdl", "aspect") -> ChannelMenu(repo, item, null, opts, null, inPlayer = true,
                    onGuide = { dialog = null; layer = LiveOverlay.Layer.GUIDE }) { favTick++; dialog = null }
                else -> ChoiceDialog(title, opts) { dialog = null }
            }
        }
    }
}

/**
 * A short menu: title and the options valid for the item. One Back closes it and focus returns to the item that
 * opened it (see PopupFrame). There is no Close row; Exit (where offered) still confirms before leaving the app.
 */
@Composable
fun ChoiceDialog(title: String, opts: List<Pair<String, () -> Unit>>, focusKey: Any? = title, hint: String = "", onClose: () -> Unit) {
    val first = remember { FocusRequester() }
    // Up on the first entry goes to the last one, Down on the last goes to the first
    val reqs = remember(opts.size) { List(opts.size) { if (it == 0) first else FocusRequester() } }
    var cur by remember(opts.size) { mutableIntStateOf(0) }
    val menuState = androidx.compose.foundation.lazy.rememberLazyListState()
    val menuScope = rememberCoroutineScope()
    val hasIcons = remember(opts.size, title) { opts.any { menuIcon(it.first) != null } }
    LaunchedEffect(focusKey, opts.size) { delay(60); runCatching { first.requestFocus() } }
    // Phone: a full-width sheet from the bottom with big touch rows; TV: the compact panel on the right
    val phone = !rememberIsTv()
    val maxH = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.72f).dp
    PopupFrame(onClose, alignment = if (phone) Alignment.BottomCenter else Alignment.CenterEnd) {
        Column(
            (if (phone) Modifier.navigationBarsPadding().padding(horizontal = 10.dp, vertical = 10.dp).fillMaxWidth().heightIn(max = maxH)
             else Modifier.padding(end = 48.dp).widthIn(min = 252.dp, max = 340.dp).heightIn(max = 440.dp))
                .glassSurface(RoundedCornerShape(Radii.panel))
                .padding(horizontal = 10.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(title, color = Pal.Text2, fontSize = Ts.HEAD.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Clip,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp).then(if (opts.isEmpty()) Modifier.focusRequester(first).focusable() else Modifier))
            Spacer(Modifier.height(2.dp))
            LazyColumn(Modifier.weight(1f, fill = false).onPreviewKeyEvent { e ->
                val last = opts.size - 1
                if (e.type != KeyEventType.KeyDown || last < 1) return@onPreviewKeyEvent false
                val to = when { e.key == Key.DirectionUp && cur == 0 -> last; e.key == Key.DirectionDown && cur == last -> 0; else -> -1 }
                if (to < 0) return@onPreviewKeyEvent false
                menuScope.launch { runCatching { menuState.scrollToItem(to) }; delay(40); runCatching { reqs[to].requestFocus() } }
                true
            }, state = menuState, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                itemsIndexed(opts) { i, (label, action) ->
                    MenuEntry(label, action, Modifier.focusRequester(reqs.getOrElse(i) { first }).onFocusChanged { if (it.isFocused) cur = i }, iconSlot = hasIcons)
                }
            }
            if (hint.isNotEmpty()) Text(hint, color = Pal.Dim, fontSize = Ts.CAPTION.sp, lineHeight = (Ts.CAPTION + 4).sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
        }
    }
}

/** One compact premium menu button: brand-blue pill and light text when focused. */
@Composable
fun MenuEntry(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, dim: Boolean = false, iconSlot: Boolean = false) {
    var f by remember { mutableStateOf(false) }
    val touch = !rememberIsTv()   // phone: rows at least 48 dp tall
    val bg by androidx.compose.animation.animateColorAsState(
        when { f -> Pal.FocusPill; dim -> Color.Transparent; else -> Pal.Soft },
        Motion.colorSpec(), label = "menuBg")
    val s by androidx.compose.animation.core.animateFloatAsState(if (f) 1.03f else 1f, Motion.focusSpec(), label = "menuScale")
    Box(
        modifier.fillMaxWidth().popupOpener().onFocusChanged { f = it.isFocused }
            .graphicsLayer { scaleX = s; scaleY = s }
            .clip(RoundedCornerShape(Radii.row))
            .background(bg)
            .focusRing(if (f) 1f else 0f, RoundedCornerShape(Radii.row))
            .clickable(onClick = onClick)
            .heightIn(min = if (touch) 48.dp else 0.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        val tint = when { f -> Pal.OnFocusPill; dim -> Pal.Dim; else -> Pal.Text }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (iconSlot) {
                val ic = menuIcon(label)
                if (ic != null) androidx.compose.material3.Icon(ic, null, tint = tint, modifier = Modifier.size(18.dp)) else Spacer(Modifier.size(18.dp))
            }
            FitText(label, color = tint, fontSize = Ts.HEAD.sp,
                fontWeight = if (f) FontWeight.SemiBold else FontWeight.Medium)
        }
    }
}

/** An icon for a menu entry, from its words (null: none). Menus that have any icon keep one aligned column for all. */
fun menuIcon(label: String): ImageVector? {
    val l = label.trim().trimStart('✓').trim().lowercase()
    return when {
        l.startsWith("unmute") -> Ic.VolumeUp
        l.startsWith("mute") -> Ic.VolumeOff
        l.startsWith("remove from") -> Ic.StarOutline
        l.contains("favourite") || l.contains("watchlist") || l.contains("my channels") || l.startsWith("add to") -> Ic.Star
        l.startsWith("hide") || l == "only inactive" -> Ic.EyeOff
        l.startsWith("show") || l == "only active" || l.contains("selector mode") -> Ic.Eye
        l.startsWith("catalog selector") -> Ic.Channels
        l.startsWith("load more") -> Ic.Download
        l.startsWith("audio") -> Ic.Audio
        l.startsWith("subtitle") -> Ic.Subtitles
        l.startsWith("picture") -> Ic.Aspect
        l.startsWith("reload") || l.startsWith("retry") -> Ic.Restart
        l.startsWith("reorder") || l.startsWith("move") -> Ic.Move
        l.startsWith("play") || l.startsWith("resume") -> Ic.Play
        l.startsWith("episodes") || l.startsWith("details") || l.startsWith("stream details") -> Ic.Info
        l.startsWith("languages") -> Ic.Globe
        l.startsWith("go to") || l.startsWith("home") -> Ic.Back
        else -> null
    }
}

@Composable
private fun CtrlButton(icon: ImageVector, desc: String, onClick: () -> Unit, modifier: Modifier = Modifier,
                      big: Boolean = false, enabled: Boolean = true, compact: Boolean = false) {
    var f by remember { mutableStateOf(false) }
    val sz = when { compact && big -> 56.dp; compact -> 40.dp; big -> 72.dp; else -> 52.dp }
    Box(
        modifier.size(sz).popupOpener().onFocusChanged { f = it.isFocused }.clip(CircleShape)
            .background(if (f) Color.White else Color(0x40FFFFFF))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, desc, tint = when { f -> Color.Black; enabled -> Color.White; else -> Color(0x66FFFFFF) },
            modifier = Modifier.size(when { compact && big -> 32.dp; compact -> 22.dp; big -> 40.dp; else -> 28.dp }))
    }
}

@Composable
private fun SeekBar(pos: Long, dur: Long, buffered: Long, fr: FocusRequester, onSeekBy: (Long) -> Unit, onSeekTo: (Long) -> Unit, modifier: Modifier = Modifier) {
    var f by remember { mutableStateOf(false) }
    var dragFrac by remember { mutableStateOf<Float?>(null) }
    val frac = dragFrac ?: if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
    val bufFrac = if (dur > 0) (buffered.toFloat() / dur).coerceIn(0f, 1f) else 0f
    BoxWithConstraints(
        modifier.height(36.dp)
            .focusRequester(fr)
            .onFocusChanged { f = it.isFocused }
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (e.key) {
                    Key.DirectionLeft -> { onSeekBy(-SEEK_MS); true }
                    Key.DirectionRight -> { onSeekBy(SEEK_MS); true }
                    else -> false
                }
            }
            .focusable()
            .pointerInput(dur) {
                detectTapGestures { o -> if (dur > 0) onSeekTo((o.x / size.width * dur).toLong()) }
            }
            .pointerInput(dur) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> dragFrac = (o.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = { dragFrac?.let { if (dur > 0) onSeekTo((it * dur).toLong()) }; dragFrac = null },
                    onDragCancel = { dragFrac = null },
                    onHorizontalDrag = { ch, _ -> dragFrac = (ch.position.x / size.width).coerceIn(0f, 1f) }
                )
            },
        contentAlignment = Alignment.CenterStart
    ) {
        val h = if (f) 8.dp else 5.dp
        Box(Modifier.fillMaxWidth().height(h).clip(RoundedCornerShape(4.dp)).background(Color(0x55FFFFFF)))
        Box(Modifier.fillMaxWidth(bufFrac).height(h).clip(RoundedCornerShape(4.dp)).background(Color(0x88FFFFFF)))
        Box(Modifier.fillMaxWidth(frac).height(h).clip(RoundedCornerShape(4.dp)).background(Pal.Accent))
        val knob = if (f) 22.dp else 14.dp
        Box(
            Modifier.offset(x = (maxWidth * frac - knob / 2).coerceAtLeast(0.dp)).size(knob).clip(CircleShape)
                .background(if (f) Color.White else Pal.Accent)
        )
    }
}

@Composable
private fun Controls(
    item: Item, live: Boolean, list: List<Item>, idx: Int, playing: Boolean, pos: Long, dur: Long, buffered: Long,
    canSeek: Boolean, isFav: Boolean, aspect: String, barPos: String, isTv: Boolean, hasNext: Boolean, hasAudio: Boolean, hasSubs: Boolean,
    playFr: FocusRequester, seekFr: FocusRequester,
    onPlay: () -> Unit, onSeekBy: (Long) -> Unit, onSeekTo: (Long) -> Unit,
    onPrev: () -> Unit, onNext: () -> Unit, onFav: () -> Unit, onDialog: (String) -> Unit, onAspect: () -> Unit,
    onMove: () -> Unit, onTouch: () -> Unit, landscape: Boolean = false, onFullscreen: (() -> Unit)? = null,
    compact: Boolean = false, startGuard: androidx.compose.ui.unit.Dp = 0.dp, onOverflow: (List<BarAction>) -> Unit = {}
) {
    val pad = if (isTv) 40.dp else 16.dp
    if (isTv) {
        TvControls(item, live, list, idx, playing, pos, dur, buffered, canSeek, aspect, hasNext, hasAudio, hasSubs, playFr, seekFr,
            onPlay, onSeekBy, onSeekTo, onPrev, onNext, onDialog, onFullscreen, landscape, onOverflow)
        return
    }
    Box(Modifier.fillMaxSize()) {
        // Top: title, favourite, options (Back = system / remote Back)
        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                .padding(start = pad + startGuard, end = pad, top = if (isTv) 24.dp else 12.dp, bottom = if (isTv) 24.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 14.dp)
        ) {
            Column(Modifier.weight(1f)) {
                FitText((if (live && item.num > 0) "${item.num}  " else "") + (if (live) ChannelTitle.pretty(item.name) else item.name), color = Color.White,
                    fontSize = Ts.TITLE.sp, fontWeight = FontWeight.SemiBold)
                val sub = listOfNotNull(
                    item.season.ifEmpty { null },
                    if (list.size > 1) "${idx + 1} / ${list.size}" else null
                ).joinToString("  ·  ")
                if (sub.isNotEmpty()) Text(sub, color = Pal.Dim, fontSize = Ts.HEAD.sp, maxLines = 1)
            }
            CtrlButton(if (isFav) Ic.Star else Ic.StarOutline, "Favorite", onFav, compact = compact)
            if (onFullscreen != null) CtrlButton(if (landscape) Ic.FullscreenExit else Ic.Fullscreen,
                if (landscape) "Exit Fullscreen" else "Fullscreen", onFullscreen, compact = compact)
        }

        // Centre: prev, -10, play/pause, +10, next — tighter in portrait so they are not squashed
        Row(
            Modifier.align(Alignment.Center),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isTv) 28.dp else if (compact) 8.dp else 18.dp)
        ) {
            if (list.size > 1) CtrlButton(Ic.Prev, if (live) "Previous channel" else "Previous", onPrev, compact = compact)
            if (!live) CtrlButton(Ic.Rewind, "Back 10 seconds", { onSeekBy(-SEEK_MS) }, enabled = canSeek, compact = compact)
            CtrlButton(if (playing) Ic.Pause else Ic.Play, if (playing) "Pause" else "Play", onPlay, Modifier.focusRequester(playFr), big = true, compact = compact)
            if (!live) CtrlButton(Ic.Forward, "Forward 10 seconds", { onSeekBy(SEEK_MS) }, enabled = canSeek, compact = compact)
            if (hasNext) CtrlButton(Ic.Next, if (live) "Next channel" else "Next", onNext, compact = compact)
        }

        // Option buttons (1.68): bottom by default, one line, the vertical ⋮ last (no "More"). Moved left / right they
        // become one column there; the position is saved and comes back next time.
        val actions = buildList {
            if (hasAudio || !live) add(BarAction("audio", Ic.Audio, "Audio", { onDialog("audio") }))
            add(BarAction("subs", Ic.Subtitles, "Subtitles", { onDialog("subs") }))
            add(BarAction("aspect", Ic.Aspect, when (aspect) { "fill" -> "Fill"; "zoom" -> "Zoom"; else -> "Fit" }, onAspect))
            add(BarAction("move", Ic.Move, "Move", onMove))
        }
        val opts: @Composable (Boolean) -> Unit = { vertical ->
            OptionsBar(actions, onMore = { onDialog("menu") }, onOverflow = onOverflow, large = landscape, vertical = vertical,
                stacked = compact && !vertical)
        }
        // Bottom: seek bar / live badge (+ options when bar is at the bottom)
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xDD000000))))
                .padding(horizontal = pad, vertical = if (isTv) 24.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!live) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(fmt(pos), color = Color.White, fontSize = Ts.HEAD.sp)
                    SeekBar(pos, dur, buffered, seekFr, onSeekBy, onSeekTo, Modifier.weight(1f))
                    Text(if (dur > 0) fmt(dur) else "--:--", color = Color.White, fontSize = Ts.HEAD.sp)
                }
            } else {
                Text("● LIVE", color = Pal.Live, fontSize = Ts.HEAD.sp, fontWeight = FontWeight.Bold)
            }
            if (barPos == "bottom") {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) { opts(false) }
            }
        }
        if (barPos != "bottom") {
            Box(
                Modifier.align(if (barPos == "left") Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 12.dp).background(Color(0xAA000000), RoundedCornerShape(14.dp)).padding(8.dp)
            ) { opts(true) }
        }
    }
}

/** OpenSubtitles search for [item]: TMDB / IMDb ids when known (the show's ids for an episode), else the title. */
private suspend fun subtitleQuery(repo: Repo, item: Item, lang: String): OpenSubs.Query = withContext(Dispatchers.IO) {
    val episode = item.isEpisodeLike()
    val parent = if (item.isEpisode()) repo.store.parentOf(item) else null
    val show = parent ?: item
    val meta = runCatching { Tmdb.get(show) }.getOrNull()?.takeIf { it.found }
    val epNo = if (episode) EpisodeOrder.episodeNo(item) else 0
    val season = if (episode) EpisodeOrder.seasonNo(item).takeIf { it > 0 } ?: (if (epNo > 0) 1 else 0) else 0
    OpenSubs.Query(tmdbId = meta?.tmdbId ?: 0, imdbId = meta?.imdbId.orEmpty(),
        title = Names.title(show.parsed.title.ifBlank { show.name }), year = meta?.year?.ifBlank { null } ?: show.year.take(4),
        season = season, episode = epNo, lang = lang)
}

/**
 * TV / D-pad controls: a standard player bar under the video and nothing at the sides. Seek bar on top, then
 * previous · −10 s · play/pause · +10 s · next on the left and audio · subtitles · picture · ⋮ on the right (1.68).
 * Play/pause has focus when the bar opens; Up reaches the seek bar (Left / Right seek there).
 */
@Composable
private fun TvControls(
    item: Item, live: Boolean, list: List<Item>, idx: Int, playing: Boolean, pos: Long, dur: Long, buffered: Long,
    canSeek: Boolean, aspect: String, hasNext: Boolean, hasAudio: Boolean, hasSubs: Boolean,
    playFr: FocusRequester, seekFr: FocusRequester,
    onPlay: () -> Unit, onSeekBy: (Long) -> Unit, onSeekTo: (Long) -> Unit,
    onPrev: () -> Unit, onNext: () -> Unit, onDialog: (String) -> Unit,
    onFullscreen: (() -> Unit)? = null, landscape: Boolean = false, onOverflow: (List<BarAction>) -> Unit = {}
) {
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000), Color(0xEE000000))))
                .padding(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FitText((if (live && item.num > 0) "${item.num}  " else "") + (if (live) ChannelTitle.pretty(item.name) else item.name), color = Color.White,
                fontSize = Ts.HEAD.sp, fontWeight = FontWeight.SemiBold)
            val sub = listOfNotNull(
                item.season.ifEmpty { null },
                if (list.size > 1) "${idx + 1} / ${list.size}" else null
            ).joinToString("  ·  ")
            if (sub.isNotEmpty()) Text(sub, color = Pal.Dim, fontSize = Ts.CAPTION.sp, maxLines = 1)
            if (!live) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(fmt(pos), color = Color.White, fontSize = Ts.CAPTION.sp)
                    SeekBar(pos, dur, buffered, seekFr, onSeekBy, onSeekTo, Modifier.weight(1f))
                    Text(if (dur > 0) fmt(dur) else "--:--", color = Color.White, fontSize = Ts.CAPTION.sp)
                }
            } else {
                Text("● LIVE", color = Pal.Live, fontSize = Ts.CAPTION.sp, fontWeight = FontWeight.Bold)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (list.size > 1) CtrlButton(Ic.Prev, if (live) "Previous channel" else "Previous", onPrev, compact = true)
                if (!live) CtrlButton(Ic.Rewind, "Back 10 seconds", { onSeekBy(-SEEK_MS) }, enabled = canSeek, compact = true)
                CtrlButton(if (playing) Ic.Pause else Ic.Play, if (playing) "Pause" else "Play", onPlay, Modifier.focusRequester(playFr), compact = true, big = true)
                if (!live) CtrlButton(Ic.Forward, "Forward 10 seconds", { onSeekBy(SEEK_MS) }, enabled = canSeek, compact = true)
                if (hasNext) CtrlButton(Ic.Next, if (live) "Next channel" else "Next episode", onNext, compact = true)
                // 1.68: Netflix-style labelled options on the same line, the vertical ⋮ last (no "More")
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    OptionsBar(buildList {
                        if (hasAudio || !live) add(BarAction("audio", Ic.Audio, "Audio", { onDialog("audio") }))
                        add(BarAction("subs", Ic.Subtitles, if (hasSubs) "Subtitles" else "No subtitles", { onDialog("subs") }))
                        add(BarAction("aspect", Ic.Aspect, "Picture: " + aspect.replaceFirstChar { it.uppercase() }, { onDialog("aspect") }))
                        if (onFullscreen != null) add(BarAction("fs", if (landscape) Ic.FullscreenExit else Ic.Fullscreen,
                            if (landscape) "Exit Fullscreen" else "Fullscreen", onFullscreen))
                    }, onMore = { onDialog("menu") }, onOverflow = onOverflow, large = false)
                }
            }
        }
    }
}
