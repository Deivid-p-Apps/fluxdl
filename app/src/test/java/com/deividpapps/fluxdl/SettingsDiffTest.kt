package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.data.changedSettingsKeys
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsDiffTest {

    @Test
    fun unchangedWritesNothing() {
        val s = AppSettings()
        assertEquals(emptyList<String>(), changedSettingsKeys(s, s.copy()))
    }

    @Test
    fun onlyChangedKeysAreWritten() {
        val before = AppSettings(browserHistory = "historico-longo")
        val next = before.copy(themeMode = "DARK", maxConcurrent = 5)
        // Histórico intacto não é reescrito a cada toque em settings.
        assertEquals(
            listOf("themeMode", "maxConcurrent"),
            changedSettingsKeys(before, next)
        )
    }

    @Test
    fun historyChangeWritesOnlyHistory() {
        val before = AppSettings()
        val next = before.copy(browserHistory = "novo")
        assertEquals(listOf("browserHistory"), changedSettingsKeys(before, next))
    }
}
