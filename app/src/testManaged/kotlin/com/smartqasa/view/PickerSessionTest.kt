package com.smartqasa.view

import com.smartqasa.view.apps.PickerSession
import kotlin.test.*

class PickerSessionTest {
    @Test fun onlyOneQuickUnlockedLocalDocumentMayContinueTheOriginalSession() {
        val pick = PickerSession(100L)
        assertTrue(pick.take(300099, sameHome = true, unlocked = true, localDocument = true))
        assertFalse(pick.take(300099, true, true, true))
        assertFalse(PickerSession(100L).take(300100, true, true, true))
        assertFalse(PickerSession(100L).take(90, true, true, true))
        assertFalse(PickerSession(100L).take(200, true, false, true))
        assertFalse(PickerSession(100L).take(200, false, true, true))
        assertFalse(PickerSession(100L).take(200, true, true, false))
        val interrupted = PickerSession(10)
        interrupted.revoke()
        assertFalse(interrupted.take(30, true, true, true))
    }
}
