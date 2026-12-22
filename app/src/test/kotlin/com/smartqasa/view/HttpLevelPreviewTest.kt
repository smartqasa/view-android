package com.smartqasa.view

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.RadioButton
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import com.smartqasa.view.connection.Grant
import com.smartqasa.view.connection.Registration
import com.smartqasa.view.connection.SetupState
import com.smartqasa.view.core.Dashboard
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HttpLevelPreviewTest {
    @Test @Config(qualifiers = "w390dp-h844dp-notnight-xhdpi")
    fun light() = draw("light", 780, 1688, null)

    @Test @Config(qualifiers = "w360dp-h780dp-night-xhdpi")
    fun dark() = draw("dark", 720, 1560, R.id.lessSecure)

    @Test @Config(qualifiers = "w390dp-h844dp-notnight-xhdpi")
    fun localIPv6() = draw("ipv6", 780, 1688, R.id.mostSecure, "http://[::1]:8123")

    @Test @Config(qualifiers = "w360dp-h780dp-night-xhdpi")
    fun longServerName() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.4f)
        try {
            draw("long", 720, 1560, R.id.mostSecure,
                "http://home-assistant-dedicated-display.downstairs.network.local:8123")
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    private fun draw(name: String, w: Int, h: Int, selected: Int?, origin: String = "http://homeassistant.local:8123") {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val draft = ViewModelProvider(activity)[SetupState::class.java]
        draft.site = checkNotNull(Dashboard.forSetup(origin))
        draft.grant = Grant("test", "test", 120)
        draft.registered(Registration("test_installation", null)) { _, _ -> error("Missing choice") }
        activity.findViewById<View>(R.id.next).performClick()
        activity.findViewById<View>(R.id.skipLocation).performClick()
        if (selected != null) activity.findViewById<RadioButton>(selected).apply {
            performClick()
            jumpDrawablesToCurrentState()
        }
        val root = activity.findViewById<View>(android.R.id.content)
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        val address = activity.findViewById<TextView>(R.id.httpServer)
        assertTrue(address.text == origin)
        assertTrue(address.layout.getLineEnd(address.lineCount - 1) == origin.length)
        assertTrue((0 until address.lineCount).none { address.layout.getEllipsisCount(it) > 0 })
        val image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        image.eraseColor(activity.getColor(R.color.canvas))
        root.draw(Canvas(image))
        for (id in listOf(R.id.mostSecure, R.id.lessSecure)) {
            val choice = activity.findViewById<RadioButton>(id)
            assertTrue(choice.width > 0 && choice.height > 0)
            assertTrue(choice.isChecked == (id == selected))
        }
        val path = File("build/reports/previews/http-security-$name.png")
        checkNotNull(path.parentFile).mkdirs()
        path.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        controller.pause().stop().destroy()
    }
}
