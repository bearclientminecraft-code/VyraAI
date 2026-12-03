package com.vyra.eyetransfer.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.ui.theme.VyraColors

@Composable
fun AppHeader(@StringRes subtitle: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 3.dp, height = 36.dp).background(VyraColors.Accent))
        Column(Modifier.padding(start = 12.dp).semantics(mergeDescendants = true) { heading() }) {
            Text(
                stringResource(R.string.app_name), color = VyraColors.TextPrimary, fontSize = 26.sp,
                fontWeight = FontWeight.Bold, letterSpacing = 6.sp
            )
            Text(
                stringResource(subtitle), color = VyraColors.TextMuted, fontSize = 11.sp,
                letterSpacing = 3.sp
            )
        }
    }
}
