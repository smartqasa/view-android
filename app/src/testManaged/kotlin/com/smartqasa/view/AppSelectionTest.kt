package com.smartqasa.view

import com.smartqasa.view.apps.*
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppSelectionTest {
    private val app = AppSnapshot("com.example.reader", "1.0", 1, "a".repeat(64), "Reader", 10, 20, 30)
    private val id = "f".repeat(32)

    @Test fun bindsItemToOneListAndDoesNotTransferUsageOrPersistedIdentifiers() {
        val selection = AppSelection(id, listOf(app), 100)
        val data = selection.frame(255)
        assertEquals(255, data.first().toInt() and 255)
        assertEquals(id, String(data, 1, 32))
        val entry = JSONObject(String(data, 33, data.size - 33)).getJSONArray("apps").getJSONObject(0)
        assertEquals(6, entry.length())
        assertFalse(entry.has("uid") || entry.has("lastUpdate"))
        val key = entry.getString("item_id")
        assertTrue(key.matches(Regex("[0-9a-f]{32}")))
        assertEquals(app, selection.resolve(id, key, 120099))
        assertFailsWith<Refusal> { selection.resolve(id, key, 120100) }
        assertFailsWith<Refusal> { selection.resolve("b".repeat(32), key, 110) }
        assertFailsWith<Refusal> { selection.resolve(id, app.app, 110) }
        assertFailsWith<Refusal> { AppSelection(id, listOf(app), 100).resolve(id, key, 110) }
        assertFailsWith<Refusal> { AppSelection(id, listOf(app, app), 100) }
        assertFailsWith<Refusal> { AppSelection(id, List(513) { app.copy(app = "org.reader$it") }, 100) }
        assertFailsWith<Refusal> { selection.frame(0) }
    }
}
