package com.vyra.eyetransfer.data.settings

import android.content.Context
import com.vyra.eyetransfer.core.localization.AppLanguage

/** Persists the chosen interface language in app-private SharedPreferences (survives restarts). */
class LanguageSettings(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** The saved language, or one derived from [systemLanguage] when nothing has been saved yet. */
    fun current(systemLanguage: String?): AppLanguage =
        AppLanguage.fromTag(prefs.getString(KEY_LANGUAGE, null))
            ?: AppLanguage.forSystemLanguage(systemLanguage)

    /** Writes synchronously so the value is on disk before the activity is recreated. */
    fun save(language: AppLanguage): Boolean =
        prefs.edit().putString(KEY_LANGUAGE, language.tag).commit()

    private companion object {
        const val PREFS_NAME = "vyra_settings"
        const val KEY_LANGUAGE = "language"
    }
}
