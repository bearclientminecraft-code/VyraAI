package com.vyra.eyetransfer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.ui.theme.VyraColors

/** Bordered preview area shared by photo and video cards. Height adapts to small screens. */
@Composable
fun MediaFrame(
    loadingMessage: String?,
    dimWhenLoading: Boolean,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(4.dp)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val proportional = maxWidth * 0.75f
        val frameHeight = if (proportional < 280.dp) proportional else 280.dp
        Box(
            Modifier
                .fillMaxWidth()
                .height(frameHeight)
                .clip(shape)
                .background(VyraColors.Background)
                .border(1.dp, VyraColors.Border, shape),
            contentAlignment = Alignment.Center
        ) {
            content()
            if (loadingMessage != null) LoadingOverlay(loadingMessage, dimWhenLoading)
        }
    }
}

/** Select button when empty; Replace + Remove otherwise (stacked on narrow screens). */
@Composable
fun MediaActions(
    hasMedia: Boolean,
    enabled: Boolean,
    selectLabel: String,
    replaceLabel: String,
    removeLabel: String,
    onSelect: () -> Unit,
    onRemove: () -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        when {
            !hasMedia -> VyraButton(selectLabel, onSelect, Modifier.fillMaxWidth(), enabled, primary = true)
            maxWidth < 380.dp -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                VyraButton(replaceLabel, onSelect, Modifier.fillMaxWidth(), enabled)
                VyraButton(removeLabel, onRemove, Modifier.fillMaxWidth(), enabled)
            }
            else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VyraButton(replaceLabel, onSelect, Modifier.weight(1f), enabled)
                VyraButton(removeLabel, onRemove, Modifier.weight(1f), enabled)
            }
        }
    }
}

@Composable
fun ErrorRow(message: String, onDismiss: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(message, color = VyraColors.ErrorText, fontSize = 13.sp, modifier = Modifier.weight(1f))
        TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.btn_dismiss), color = VyraColors.TextPrimary)
        }
    }
}

@Composable
fun InfoRow(label: String, value: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, color = VyraColors.TextMuted, fontSize = 13.sp)
        Text(
            value, color = VyraColors.TextPrimary, fontSize = 13.sp,
            textAlign = TextAlign.End, maxLines = 3, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 16.dp)
        )
    }
}

@Composable
private fun LoadingOverlay(message: String, dim: Boolean) {
    Box(
        Modifier
            .fillMaxSize()
            .background(if (dim) Color(0x99000000) else Color.Transparent)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = VyraColors.Accent, strokeWidth = 3.dp, modifier = Modifier.size(32.dp))
            Text(
                message, color = VyraColors.TextPrimary, fontSize = 13.sp,
                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 10.dp, start = 8.dp, end = 8.dp)
            )
        }
    }
}
