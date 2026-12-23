package com.smartqasa.view.auto

import androidx.car.app.OnDoneCallback
import androidx.car.app.model.CarColor
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.TabTemplate
import com.smartqasa.view.R
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class CarTemplatesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val door = AutoItem("cover.garage", "Garage", "auto", "toggle", true, "closed", "Closed", true, "garage")
    private val porch = AutoItem("light.porch", "Porch lights", "porch", "toggle", false, "on", "On", true, "")
    private val arrive = AutoItem("scene.arrive", "Arrive home", "arrive", "run", false, "unknown", "Run scene", true, "")
    private val hidden = AutoItem("", "Unavailable", "auto", "status", false, "unavailable", "", false, "")
    private val tabs = listOf(
        AutoTab("Favorites", "favorites", "grid", listOf(door, hidden, porch, arrive)),
        AutoTab("Scenes", "scenes", "grid", emptyList()),
        AutoTab("Status", "status", "list", listOf(door.copy(action = "status"), door.copy(state = "opening"))),
    )
    private val done = object : OnDoneCallback {}
    private var tapped: CarTarget? = null
    private var selected = 0
    private var next = CarPage()
    private fun browse(api: Int = 6, page: CarPage = CarPage(), limit: Int = 6, pending: CarTarget? = null,
        groups: List<AutoTab> = tabs) = CarTemplates(app, api, limit, limit).browse(
        AutoLayout(1, groups), page, selected, pending, { selected = it }, { next = it }, { tapped = it })

    @Test fun tabbedGridRespectsOriginalSlotsAndKeepsStateSeparateFromLabels() {
        val root = assertIs<TabTemplate>(browse())
        assertEquals(listOf("Favorites", "Scenes", "Status"), root.tabs.map { it.title.toString() })
        assertEquals("0", root.activeTabContentId)
        val grid = assertIs<GridTemplate>(root.tabContents.template)
        val cells = grid.singleList!!.items.map { it as GridItem }
        assertEquals(listOf("Garage", "Unavailable", "Porch lights", "Arrive home"), cells.map { it.title.toString() })
        assertEquals(listOf("Closed", "Unavailable", "On", "Run scene"), cells.map { it.text.toString() })
        assertEquals(listOf(CarColor.BLUE, CarColor.DEFAULT, CarColor.YELLOW, CarColor.GREEN), cells.map { it.image!!.tint })
        assertNull(cells[1].onClickDelegate)
        cells[2].onClickDelegate!!.sendClick(done)
        assertEquals(CarTarget(0, 2), tapped)
        root.tabCallbackDelegate.sendTabSelected("missing", done)
        assertEquals(0, selected)
        root.tabCallbackDelegate.sendTabSelected("2", done)
        val status = assertIs<TabTemplate>(browse())
        assertEquals("2", status.activeTabContentId)
        val list = assertIs<ListTemplate>(status.tabContents.template)
        assertTrue(list.singleList!!.items.all { (it as Row).onClickDelegate == null })
        status.tabCallbackDelegate.sendTabSelected("1", done)
        assertIs<MessageTemplate>(assertIs<TabTemplate>(browse()).tabContents.template)
    }

    @Test fun olderHostsUseBrowsableGroupsForBothGridsAndLists() {
        for (api in 3..5) {
            val home = assertIs<ListTemplate>(browse(api))
            val rows = home.singleList!!.items.map { it as Row }
            assertTrue(rows.all { it.isBrowsable })
            rows.first().onClickDelegate!!.sendClick(done)
            assertIs<GridTemplate>(browse(api, next))
            rows.last().onClickDelegate!!.sendClick(done)
            assertIs<ListTemplate>(browse(api, next))
        }
    }

    @Test fun narrowHostsOfferMoreInsteadOfDroppingItems() {
        val six = tabs.first().copy(items = List(6) { porch.copy(label = "Light ${it + 1}") })
        val groups = listOf(six, tabs.last())
        val grid = assertIs<GridTemplate>(assertIs<TabTemplate>(browse(limit = 4, groups = groups)).tabContents.template)
        val page = grid.singleList!!.items
        assertEquals(4, page.size)
        val more = page.last() as GridItem
        assertEquals("More", more.title.toString())
        more.onClickDelegate!!.sendClick(done)
        assertEquals(CarPage(0, 3), next)
        val remaining = assertIs<GridTemplate>(browse(page = next, limit = 4, groups = groups))
        (remaining.singleList!!.items.last() as GridItem).onClickDelegate!!.sendClick(done)
        assertEquals(CarTarget(0, 5), tapped)
    }

    @Test fun sendingDisablesEveryTapAndConfirmationNamesTheActualOperation() {
        val waiting = assertIs<TabTemplate>(browse(pending = CarTarget(0, 0)))
        val cells = (waiting.tabContents.template as GridTemplate).singleList!!.items.map { it as GridItem }
        assertTrue(cells.all { it.onClickDelegate == null })
        assertEquals("Sending…", cells.first().text.toString())
        val choices = mutableListOf<Boolean>()
        val templates = CarTemplates(app, 6, 6, 6)
        val prompt = assertIs<MessageTemplate>(templates.confirmation(door, { choices += false }, { choices += true }))
        assertEquals("Open Garage?", prompt.message.toString())
        assertEquals(listOf("Cancel", "Open"), prompt.actions.map { it.title.toString() })
        assertTrue(choices.isEmpty())
        prompt.actions.first().onClickDelegate!!.sendClick(done)
        assertFalse(choices.single())
        prompt.actions.last().onClickDelegate!!.sendClick(done)
        assertEquals(listOf(false, true), choices)
        assertEquals("Close", door.copy(state = "open").verb())
        assertEquals("Turn off", porch.verb())
        assertEquals("Turn on", porch.copy(state = "off").verb())
        assertEquals("Run", arrive.verb())
    }

    @Test fun symbolsUseLocalDrawablesAndReflectOpeningAndLockState() {
        assertEquals(R.drawable.ic_auto_garage, carSymbol("auto", door))
        assertEquals(R.drawable.ic_auto_gate_open, carSymbol("auto", door.copy(state = "open", deviceClass = "gate")))
        assertEquals(R.drawable.ic_auto_unlocked, carSymbol("lock", door.copy(state = "unlocked")))
        for (symbol in listOf("favorites", "scenes", "status", "garage", "gate", "lock", "porch", "off",
            "sun", "moon", "trees", "car-front", "shield-check", "waves", "arrive", "leave", "house")) {
            assertNotNull(app.getDrawable(carSymbol(symbol)))
        }
    }
}
