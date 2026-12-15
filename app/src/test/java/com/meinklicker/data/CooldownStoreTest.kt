package com.meinklicker.data

import org.junit.Assert.*
import org.junit.Test

class CooldownStoreTest {
    @Test fun validatesPairAndRestoresIndependentPositions() {
        var saved: String? = null
        val store = CooldownStore(null) { saved = it }
        val initial = store.settings.value
        assertEquals(CooldownSettings(), initial)
        assertNotNull(initial.withTimes("1", "0"))
        for ((s, a) in listOf("0" to "0", "601" to "0", "1" to "1", "2" to "-1",
            "" to "0", "2.5" to "1", "1" to "", "10" to "11")) {
            assertNull(initial.withTimes(s, a))
        }
        val portrait = CooldownPosition(50, 100)
        val landscape = CooldownPosition(400, 80)
        store.update { it.withTimes("600", "599")!!.copy(portrait = portrait) }
        store.update { it.copy(landscape = landscape, enabled = true, locked = true, sound = false) }
        store.update { it.copy(seconds = 599) }
        val restored = CooldownStore(saved) { fail() }.settings.value
        assertEquals(initial.copy(seconds = 600, advance = 599, portrait = portrait,
            landscape = landscape, enabled = true, locked = true, sound = false), restored)
        assertEquals(initial, CooldownStore("bad") { fail() }.settings.value)
    }
}
