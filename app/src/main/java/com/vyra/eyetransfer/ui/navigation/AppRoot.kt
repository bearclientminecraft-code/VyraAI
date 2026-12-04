package com.vyra.eyetransfer.ui.navigation

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vyra.eyetransfer.ui.masks.MaskEditorScreen
import com.vyra.eyetransfer.ui.masks.MaskEditorViewModel
import com.vyra.eyetransfer.ui.masks.MaskEditorViewModelFactory
import com.vyra.eyetransfer.ui.screens.PhotoSlot
import com.vyra.eyetransfer.ui.screens.PhotoViewModelFactory
import com.vyra.eyetransfer.ui.screens.SourceViewModel
import com.vyra.eyetransfer.ui.presets.ConfigurationsScreen
import com.vyra.eyetransfer.ui.presets.ConfigurationsViewModel
import com.vyra.eyetransfer.ui.presets.ConfigurationsViewModelFactory
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.core.localization.AppLanguage
import com.vyra.eyetransfer.ui.components.HomeIcon
import com.vyra.eyetransfer.ui.components.SettingsIcon
import com.vyra.eyetransfer.ui.components.TransferIcon
import com.vyra.eyetransfer.ui.transfer.PhotoTransferScreen
import com.vyra.eyetransfer.ui.transfer.EyeAnalysisScreen
import com.vyra.eyetransfer.ui.components.AnalysisIcon
import com.vyra.eyetransfer.ui.screens.HomeScreen
import com.vyra.eyetransfer.ui.screens.SettingsScreen
import com.vyra.eyetransfer.ui.theme.VyraColors

enum class Tab { HOME, TRANSFER, VIDEO, ANALYSIS, SETTINGS }

/**
 * Three tabs with a bottom bar: Home, Photo Eye Transfer, Settings.
 * [onLanguageSelected] returns true when the choice was stored (the activity then recreates itself).
 */
@Composable
fun AppRoot(
    initialLanguage: AppLanguage,
    onLanguageSelected: (AppLanguage) -> Boolean
) {
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    var language by remember { mutableStateOf(initialLanguage) }
    val homeScroll = rememberScrollState()
    val settingsScroll = rememberScrollState()
    val configsScroll = rememberScrollState()
    val transferScroll = rememberScrollState()
    val analysisScroll = rememberScrollState()
    val videoScroll = rememberScrollState()
    var showConfigurations by rememberSaveable { mutableStateOf(false) }
    val app = LocalContext.current.applicationContext as Application
    val configurations: ConfigurationsViewModel = viewModel(
        key = "configurations",
        factory = remember { ConfigurationsViewModelFactory(app) }
    )
    var showMaskEditor by rememberSaveable { mutableStateOf(false) }
    // Same keys as in HomeScreen: the activity-scoped instances are shared, so the editor reads the
    // Reference Photo and its detection result without copying anything.
    val reference: SourceViewModel = viewModel(
        key = "reference_photo",
        factory = remember { PhotoViewModelFactory(app, PhotoSlot.REFERENCE) }
    )
    val maskEditor: MaskEditorViewModel = viewModel(
        key = "mask_editor",
        factory = remember { MaskEditorViewModelFactory(app) }
    )
    BackHandler(enabled = tab == Tab.HOME && showConfigurations) { showConfigurations = false }

    Column(Modifier.fillMaxSize().background(VyraColors.Background)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                Tab.HOME -> if (showMaskEditor) {
                    MaskEditorScreen(reference, maskEditor) { showMaskEditor = false }
                } else if (showConfigurations) {
                    ConfigurationsScreen(configurations, { showConfigurations = false }, configsScroll)
                } else {
                    HomeScreen(homeScroll, configurations, { showConfigurations = true }, { showMaskEditor = true })
                }
                Tab.TRANSFER -> PhotoTransferScreen(transferScroll, onOpenAnalysis = { tab = Tab.ANALYSIS })
                Tab.VIDEO -> com.vyra.eyetransfer.ui.videotransfer.VideoTransferScreen(videoScroll)
                Tab.ANALYSIS -> EyeAnalysisScreen(analysisScroll)
                Tab.SETTINGS -> SettingsScreen(
                    selected = language,
                    onSelect = { chosen ->
                        if (chosen != language && onLanguageSelected(chosen)) language = chosen
                    },
                    scrollState = settingsScroll
                )
            }
        }
        if (!(tab == Tab.HOME && showMaskEditor)) Box(Modifier.fillMaxWidth().height(1.dp).background(VyraColors.Border))
        if (!(tab == Tab.HOME && showMaskEditor)) NavigationBar(containerColor = VyraColors.Panel, tonalElevation = 0.dp) {
            val colors = NavigationBarItemDefaults.colors(
                selectedIconColor = VyraColors.AccentText,
                selectedTextColor = VyraColors.AccentText,
                unselectedIconColor = VyraColors.TextMuted,
                unselectedTextColor = VyraColors.TextMuted,
                indicatorColor = VyraColors.AccentSurface
            )
            NavigationBarItem(
                selected = tab == Tab.HOME,
                onClick = { tab = Tab.HOME; showConfigurations = false; showMaskEditor = false },
                icon = { HomeIcon(if (tab == Tab.HOME) VyraColors.AccentText else VyraColors.TextMuted) },
                label = { Text(stringResource(R.string.nav_home)) },
                colors = colors
            )
            NavigationBarItem(
                selected = tab == Tab.TRANSFER,
                onClick = { tab = Tab.TRANSFER },
                icon = { TransferIcon(if (tab == Tab.TRANSFER) VyraColors.AccentText else VyraColors.TextMuted) },
                label = { Text(stringResource(R.string.nav_transfer)) },
                colors = colors
            )
            NavigationBarItem(
                selected = tab == Tab.VIDEO,
                onClick = { tab = Tab.VIDEO },
                icon = { com.vyra.eyetransfer.ui.components.VideoIcon(if (tab == Tab.VIDEO) VyraColors.AccentText else VyraColors.TextMuted) },
                label = { Text(stringResource(R.string.nav_video)) },
                colors = colors
            )
            NavigationBarItem(
                selected = tab == Tab.ANALYSIS,
                onClick = { tab = Tab.ANALYSIS },
                icon = { AnalysisIcon(if (tab == Tab.ANALYSIS) VyraColors.AccentText else VyraColors.TextMuted) },
                label = { Text(stringResource(R.string.nav_analysis)) },
                colors = colors
            )
            NavigationBarItem(
                selected = tab == Tab.SETTINGS,
                onClick = { tab = Tab.SETTINGS },
                icon = { SettingsIcon(if (tab == Tab.SETTINGS) VyraColors.AccentText else VyraColors.TextMuted) },
                label = { Text(stringResource(R.string.nav_settings)) },
                colors = colors
            )
        }
    }
}
