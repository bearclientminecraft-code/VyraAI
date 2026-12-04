package com.vyra.eyetransfer.ui.videotransfer

import android.widget.VideoView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.core.utilities.Formatting
import com.vyra.eyetransfer.ui.components.VyraButton
import com.vyra.eyetransfer.ui.theme.VyraColors
import kotlinx.coroutines.delay

/**
 * One or two synchronized players (Original / Result / Side by side) with play, pause, seek and the
 * current position. Both players are always seeked and started together.
 */
@Composable
fun VideoPreview(paths: List<String>, aspect: Float, labels: List<String>) {
    val views = remember(paths) { arrayOfNulls<VideoView>(paths.size) }
    var playing by remember(paths) { mutableStateOf(false) }
    var position by remember(paths) { mutableIntStateOf(0) }
    var duration by remember(paths) { mutableIntStateOf(0) }
    var dragging by remember(paths) { mutableStateOf(false) }

    LaunchedEffect(paths, playing) {
        while (true) {
            val v = views.firstOrNull()
            if (v != null && !dragging) {
                position = v.currentPosition
                if (v.duration > 0) duration = v.duration
                if (playing && !v.isPlaying && position >= duration - 100 && duration > 0) playing = false
            }
            delay(200)
        }
    }
    DisposableEffect(paths) { onDispose { views.forEach { runCatching { it?.stopPlayback() } } } }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            paths.forEachIndexed { i, path ->
                Column(Modifier.weight(1f)) {
                    Text(labels.getOrElse(i) { "" }, color = VyraColors.TextMuted, fontSize = 11.sp)
                    AndroidView(
                        factory = { ctx ->
                            VideoView(ctx).apply {
                                setVideoPath(path)
                                setOnPreparedListener { mp -> mp.setVolume(if (i == 0) 1f else 0f, if (i == 0) 1f else 0f); seekTo(1) }
                                views[i] = this
                            }
                        },
                        modifier = Modifier.fillMaxWidth().aspectRatio(aspect.coerceIn(0.3f, 3f))
                    )
                }
            }
        }
        Slider(
            value = position.toFloat().coerceIn(0f, duration.toFloat().coerceAtLeast(1f)),
            onValueChange = { dragging = true; position = it.toInt() },
            onValueChangeFinished = { views.forEach { it?.seekTo(position) }; dragging = false },
            valueRange = 0f..duration.toFloat().coerceAtLeast(1f),
            colors = SliderDefaults.colors(thumbColor = VyraColors.Accent, activeTrackColor = VyraColors.Accent)
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VyraButton(stringResource(if (playing) R.string.video_pause else R.string.video_play), {
                if (playing) views.forEach { it?.pause() } else {
                    val p = views.firstOrNull()?.currentPosition ?: 0
                    views.forEach { it?.seekTo(p); it?.start() }
                }
                playing = !playing
            }, primary = true)
            Text("${Formatting.duration(position.toLong())} / ${Formatting.duration(duration.toLong())}", color = VyraColors.TextPrimary, fontSize = 13.sp)
        }
    }
}
