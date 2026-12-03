package com.vyra.eyetransfer

import android.content.Context
import android.content.res.Resources
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.vyra.eyetransfer.core.localization.AppLanguage
import com.vyra.eyetransfer.core.localization.LocaleManager
import com.vyra.eyetransfer.data.settings.LanguageSettings
import com.vyra.eyetransfer.ui.navigation.AppRoot
import com.vyra.eyetransfer.ui.theme.VyraTheme

class MainActivity : ComponentActivity() {

    /** Applies the saved language before any resources are read. */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = LanguageSettings(this)
        val initial = settings.current(Resources.getSystem().configuration.locales.get(0)?.language)
        setContent {
            VyraTheme {
                AppRoot(initialLanguage = initial, onLanguageSelected = ::changeLanguage)
            }
        }
    }

    /** Saves the language, then recreates the activity so all text switches at once. */
    private fun changeLanguage(language: AppLanguage): Boolean {
        if (!LanguageSettings(this).save(language)) return false
        recreate()
        return true
    }
}
