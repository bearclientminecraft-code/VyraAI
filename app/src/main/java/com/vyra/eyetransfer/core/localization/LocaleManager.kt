package com.vyra.eyetransfer.core.localization

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import com.vyra.eyetransfer.data.settings.LanguageSettings
import java.util.Locale

/**
 * Applies the saved interface language. Called from `Activity.attachBaseContext`, so every
 * `stringResource` / `getString` inside the activity resolves in the chosen language.
 * No extra dependency (AppCompat) is needed.
 */
object LocaleManager {
    fun wrap(base: Context): Context {
        val systemLanguage = Resources.getSystem().configuration.locales.get(0)?.language
        val language = LanguageSettings(base).current(systemLanguage)
        val locale = Locale.forLanguageTag(language.tag)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        return base.createConfigurationContext(config)
    }
}
