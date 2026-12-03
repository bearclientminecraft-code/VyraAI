package com.vyra.eyetransfer.core.localization

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppLanguageTest {
    @Test fun tagsRoundTrip() {
        for (l in AppLanguage.values()) assertEquals(l, AppLanguage.fromTag(l.tag))
    }

    @Test fun unknownOrMissingTagIsNull() {
        assertNull(AppLanguage.fromTag(null))
        assertNull(AppLanguage.fromTag("de"))
        assertNull(AppLanguage.fromTag(""))
    }

    @Test fun firstLaunchFollowsSupportedSystemLanguageElseEnglish() {
        assertEquals(AppLanguage.RUSSIAN, AppLanguage.forSystemLanguage("ru"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.forSystemLanguage("en"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.forSystemLanguage("fr"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.forSystemLanguage(null))
    }
}
