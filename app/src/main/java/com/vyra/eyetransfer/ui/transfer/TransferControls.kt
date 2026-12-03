package com.vyra.eyetransfer.ui.transfer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vyra.eyetransfer.ui.components.VyraButton
import com.vyra.eyetransfer.ui.theme.VyraColors
import java.util.Locale
import kotlin.math.abs

/** Row of mutually exclusive buttons; the selected one is drawn as primary. */
@Composable
fun ChoiceRow(labels: List<Int>, selected: Int, enabled: Boolean, onSelect: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        labels.chunked(2).forEachIndexed { row, chunk ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                chunk.forEachIndexed { i, label ->
                    val index = row * 2 + i
                    VyraButton(
                        stringResource(label), { onSelect(index) }, Modifier.weight(1f),
                        enabled = enabled, primary = index == selected
                    )
                }
            }
        }
    }
}

/** Labelled slider; [valueText] shows the current value in its unit. */
@Composable
fun AdjustSlider(
    label: Int,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onChange: (Float) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(label), color = VyraColors.TextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text(valueText, color = VyraColors.AccentText, fontSize = 13.sp)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range, enabled = enabled,
            colors = SliderDefaults.colors(thumbColor = VyraColors.Accent, activeTrackColor = VyraColors.Accent)
        )
    }
}

@Composable
fun SwitchRow(label: Int, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), color = VyraColors.TextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled, colors = SwitchDefaults.colors(checkedTrackColor = VyraColors.Accent))
    }
}

object Fmt {
    fun deg(v: Double): String = String.format(Locale.US, "%+.1f°", if (abs(v) < 0.05) 0.0 else v)
    fun degPlain(v: Double): String = String.format(Locale.US, "%.1f°", v)
    fun num(v: Double, digits: Int = 2): String = String.format(Locale.US, "%.${digits}f", v)
    fun px(v: Double): String = String.format(Locale.US, "%.0f px", v)
    fun mm(v: Double): String = String.format(Locale.US, "%.1f mm", v)
    fun pct(v: Double): String = String.format(Locale.US, "%.0f%%", v)
    fun signedPct(v: Float): String = String.format(Locale.US, "%+.0f%%", v)
    fun signed(v: Float, digits: Int = 2): String = String.format(Locale.US, "%+.${digits}f", v)
}
