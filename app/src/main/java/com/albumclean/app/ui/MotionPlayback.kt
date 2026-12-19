@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.albumclean.app.ui

import android.view.TextureView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.*
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mp4.Mp4Extractor
import com.albumclean.app.data.MotionClip
import com.albumclean.app.data.Photo
import com.albumclean.app.data.motionClip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.EOFException

@Composable
internal fun isResumed() = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value == Lifecycle.State.RESUMED

// Expose the embedded MP4 as a separate, seekable stream. Offsets in its moov box start at zero.
private class ClipSource(private val source: ContentDataSource, private val clip: MotionClip) : DataSource by source {
    override fun open(dataSpec: DataSpec): Long {
        val remaining = clip.length - dataSpec.position
        if (remaining <= 0) throw EOFException()
        val length = if (dataSpec.length == C.LENGTH_UNSET.toLong()) remaining else minOf(dataSpec.length, remaining)
        return source.open(dataSpec.buildUpon().setPosition(clip.offset + dataSpec.position).setLength(length).build())
    }
}

@Composable
internal fun rememberClip(photo: Photo): MotionClip? {
    val context = LocalContext.current
    val clip by produceState<MotionClip?>(null, photo.key) {
        value = withContext(Dispatchers.IO) { runCatching { photo.motionClip(context.contentResolver) }.getOrNull() }
    }
    return clip
}

@Composable
internal fun BoxScope.MotionPlayback(photo: Photo, clip: MotionClip, active: Boolean, detail: Boolean, zoomed: Boolean = false) {
    var finished by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    var muted by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var replay by remember { mutableIntStateOf(0) }
    // Returning from details or another screen keeps the cover in place.
    LaunchedEffect(active, zoomed) {
        if (!active || zoomed) { finished = true; muted = true }
    }
    if (!finished && active && !zoomed) key(replay) {
        ClipVideo(photo, clip, paused, muted) { error ->
            finished = true
            failed = error
        }
    }
    if (!active || zoomed) return
    Row(Modifier.align(Alignment.TopStart).padding(14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val label = when {
            failed -> "重试播放"
            !detail -> "动态照片"
            finished -> "重播"
            paused -> "继续"
            else -> "暂停"
        }
        PlaybackButton(label, "motion_play") {
            if (detail && !finished) paused = !paused
            else { paused = false; finished = false; failed = false; replay++ }
        }
        if (detail) PlaybackButton(if (muted) "打开声音" else "静音", "motion_sound") { muted = !muted }
    }
}

@Composable
private fun PlaybackButton(label: String, tag: String, onClick: () -> Unit) {
    Surface(onClick = onClick, color = Color.Black.copy(alpha = .58f), shape = RoundedCornerShape(18.dp),
        modifier = Modifier.testTag(tag)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (tag == "motion_play") {
                Glyph("motion", Modifier.size(16.dp), Color.White)
                Spacer(Modifier.width(6.dp))
            }
            Text(label, color = Color.White, fontSize = 12.sp)
        }
    }
}

@Composable
private fun BoxScope.ClipVideo(photo: Photo, clip: MotionClip, paused: Boolean, muted: Boolean, onEnd: (Boolean) -> Unit) {
    val context = LocalContext.current
    var aspect by remember { mutableFloatStateOf(1f) }
    var visible by remember { mutableStateOf(false) }
    val player = remember { ExoPlayer.Builder(context).build() }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) aspect = size.width * size.pixelWidthHeightRatio / size.height
            }
            override fun onRenderedFirstFrame() { visible = true }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) onEnd(false)
            }
            override fun onPlayerError(error: PlaybackException) { onEnd(true) }
        }
        player.addListener(listener)
        val factory = DataSource.Factory { ClipSource(ContentDataSource(context), clip) }
        val source = ProgressiveMediaSource.Factory(factory, ExtractorsFactory { arrayOf(Mp4Extractor()) })
            .createMediaSource(MediaItem.fromUri(photo.uri))
        player.volume = if (muted) 0f else 1f
        player.setMediaSource(source)
        player.prepare()
        onDispose { player.removeListener(listener); player.release() }
    }
    SideEffect {
        player.volume = if (muted) 0f else 1f
        player.playWhenReady = !paused
    }
    // TextureView follows the rotating card. The still remains visible until the first frame.
    AndroidView(factory = { TextureView(it).also(player::setVideoTextureView) },
        modifier = Modifier.align(Alignment.Center).aspectRatio(aspect)
            .graphicsLayer { alpha = if (visible) 1f else 0f }
            .then(if (visible) Modifier.testTag("motion_frame") else Modifier))
}
