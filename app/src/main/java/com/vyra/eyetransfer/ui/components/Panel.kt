package com.vyra.eyetransfer.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vyra.eyetransfer.ui.theme.VyraColors
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.ColumnScope

@Composable
fun Panel(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = VyraColors.Panel,
        shape = RoundedCornerShape(4.dp),
        border = BorderStroke(1.dp, VyraColors.Border)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                title,
                color = VyraColors.TextMuted,
                fontSize = 11.sp,
                letterSpacing = 2.sp,
                fontWeight = FontWeight.Medium
            )
            Column(Modifier.padding(top = 12.dp), content = content)
        }
    }
}
