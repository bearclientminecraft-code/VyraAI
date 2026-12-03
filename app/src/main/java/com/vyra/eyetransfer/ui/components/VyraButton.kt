package com.vyra.eyetransfer.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vyra.eyetransfer.ui.theme.VyraColors

/** Primary = solid red (one per card at most); secondary = quiet outline. Min touch target 48 dp. */
@Composable
fun VyraButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false
) {
    val shape = RoundedCornerShape(4.dp)
    val m = modifier.heightIn(min = 48.dp)
    if (primary) {
        Button(onClick = onClick, enabled = enabled, shape = shape, modifier = m) { Text(text) }
    } else {
        OutlinedButton(
            onClick = onClick, enabled = enabled, shape = shape, modifier = m,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = VyraColors.TextPrimary),
            border = BorderStroke(1.dp, VyraColors.Border)
        ) { Text(text) }
    }
}
