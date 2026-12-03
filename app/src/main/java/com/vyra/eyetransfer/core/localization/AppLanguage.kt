package com.vyra.eyetransfer.core.localization

/** Interface languages supported by the app. Pure Kotlin so it can be unit-tested on the JVM. */
enum class AppLanguage(val tag: String) {
    RUSSIAN("ru"),
    ENGLISH("en");

    companion object {
        fun fromTag(tag: String?): AppLanguage? = values().firstOrNull { it.tag == tag }

        /** First launch: follow the device language if it is supported, otherwise English. */
        fun forSystemLanguage(systemLanguage: String?): AppLanguage =
            fromTag(systemLanguage) ?: ENGLISH
    }
}
