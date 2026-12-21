package com.smartqasa.view

import androidx.test.platform.app.InstrumentationRegistry
import com.smartqasa.view.connection.DeviceIdentity
import com.smartqasa.view.connection.ViewError
import com.smartqasa.view.connection.ViewFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Exercise only reserved test origins on an isolated Android test installation. */
class ViewIdentityTest {
    @Test fun reconnectIsBoundToOneHomeAndCannotReenrollARemovedKey() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = "https://identity-a.example.org"
        val second = "https://identity-b.example.org"
        val identity = DeviceIdentity.load(context, first, null)
        val other = DeviceIdentity.load(context, second, null)
        assertNotEquals(identity.id, other.id)
        assertEquals(identity.id, DeviceIdentity.load(context, first, identity.id).id)
        assertEquals(identity.id, DeviceIdentity.load(context, first, null).id)

        fun checkRejected(home: String) {
            val error = runCatching { DeviceIdentity.load(context, home, identity.id) }.exceptionOrNull()
            assertEquals(ViewError.REVOKED, (error as? ViewFailure)?.reason)
        }

        checkRejected(second)
        SettingsStore(context).revoke(identity.id)
        checkRejected(first)
        val replacement = DeviceIdentity.load(context, first, null)
        assertNotEquals(identity.id, replacement.id)
        checkRejected(first)
        assertEquals(replacement.id, DeviceIdentity.load(context, first, replacement.id).id)
        assertEquals(other.id, DeviceIdentity.load(context, second, other.id).id)
    }
}
