package com.smartqasa.view

import com.smartqasa.view.kiosk.AppLink
import kotlin.test.*

/** The same parser is shipped by View, View Kiosk and View Managed. */
class AppLinkTest {
    @Test fun strictTargets() {
        val full = AppLink("org.Example_3", "org.Example_3.MainActivity")
        assertEquals(full.copy(component = null), AppLink.parse("app://org.Example_3"))
        assertEquals(full, AppLink.parse("app://org.Example_3/.MainActivity"))
        assertEquals(full, AppLink.parse("app://org.Example_3/org.Example_3.MainActivity"))
        assertEquals(full, AppLink.parse("intent:#Intent;component=org.Example_3/.MainActivity;end"))
        assertEquals(full.copy(data = "readerlab://read/hello"),
            AppLink.parse("intent://read/hello#Intent;scheme=readerlab;package=org.Example_3;component=org.Example_3/.MainActivity;end"))
    }

    @Test fun neverDeserializeIntentsOrAcceptUntargetedLinks() {
        for (s in listOf("one", "org..app", "a.1", "a.b/", "a.b:1", "a.b?key=1", "a.b#z",
            "user@a.b", "a.b/.Main/other", "a.b/Main", "a.b/..Main", "%61.b", "a.b/\nc", "a.é",
            "a." + "b".repeat(254), "a.b/." + "M".repeat(511))) assertNull(AppLink.parse("app://$s"), s)
        for (s in listOf("launchFlags=1", "S.browser_fallback_url=https://example.com", "S.text=abc",
            "action=android.intent.action.SEND", "SEL", "package=c.d", "component=c.d/.Main",
            "scheme=http", "category=android.intent.category.BROWSABLE")) {
            assertNull(AppLink.parse("intent:#Intent;package=a.b;$s;end"), s)
        }
        for (s in listOf("content", "file", "javascript", "data", "tel", "intent", "http", "android-app")) {
            assertNull(AppLink.parse("intent://thing#Intent;scheme=$s;package=org.reader;end"))
        }
        assertNull(AppLink.parse("intent://read#Intent;scheme=readerlab;end"))
        assertNull(AppLink.parse("intent://read?a=1#Intent;scheme=readerlab;package=org.reader;end"))
    }
}
