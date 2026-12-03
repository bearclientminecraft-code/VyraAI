package com.vyra.eyetransfer.ui.screens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.core.localization.AppLanguage
import com.vyra.eyetransfer.ui.components.AppHeader
import com.vyra.eyetransfer.ui.components.Panel
import com.vyra.eyetransfer.ui.theme.VyraColors

@Composable
fun SettingsScreen(
    selected: AppLanguage,
    onSelect: (AppLanguage) -> Unit,
    scrollState: ScrollState
) {
    Box(
        Modifier.fillMaxSize().background(VyraColors.Background).statusBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            AppHeader(R.string.settings_title)
            Panel(stringResource(R.string.settings_language)) {
                Text(
                    stringResource(R.string.settings_language_hint),
                    color = VyraColors.TextMuted, fontSize = 12.sp,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                Column(Modifier.selectableGroup()) {
                    LanguageOption(R.string.language_russian, selected == AppLanguage.RUSSIAN) {
                        onSelect(AppLanguage.RUSSIAN)
                    }
                    LanguageOption(R.string.language_english, selected == AppLanguage.ENGLISH) {
                        onSelect(AppLanguage.ENGLISH)
                    }
                }
            }
        }
    }
}

@Composable
private fun LanguageOption(name: Int, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            colors = RadioButtonDefaults.colors(
                selectedColor = VyraColors.Accent,
                unselectedColor = VyraColors.TextMuted
            )
        )
        Text(
            stringResource(name), color = VyraColors.TextPrimary, fontSize = 16.sp,
            modifier = Modifier.padding(start = 12.dp)
        )
    }
}
