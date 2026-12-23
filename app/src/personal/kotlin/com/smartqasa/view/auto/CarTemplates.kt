@file:Suppress("DEPRECATION") // Header.Builder needs car API 7. These headers also support APIs 3–6.

package com.smartqasa.view.auto

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Tab
import androidx.car.app.model.TabContents
import androidx.car.app.model.TabTemplate
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import com.smartqasa.view.R

/** Indexes always refer to the original layout, including unavailable controls. */
internal data class CarPage(val group: Int? = null, val offset: Int = 0)
internal data class CarTarget(val tab: Int, val item: Int) {
    fun find(layout: AutoLayout?) = layout?.tabs?.getOrNull(tab)?.items?.getOrNull(item)
}

internal fun AutoItem.verb(): String = when (action) {
    "open" -> "Open"
    "close" -> "Close"
    "on" -> "Turn on"
    "off" -> "Turn off"
    "run" -> "Run"
    "toggle" -> when (state) {
        "open" -> "Close"
        "closed" -> "Open"
        "on" -> "Turn off"
        "off" -> "Turn on"
        else -> "Toggle"
    }
    else -> "Confirm"
}

@DrawableRes
internal fun carSymbol(name: String, item: AutoItem? = null): Int {
    val open = item?.state in setOf("open", "opening", "on")
    val domain = item?.entity?.substringBefore('.')
    val symbol = if (name != "auto") name else when (domain) {
        "cover" -> if (item.deviceClass == "gate") "gate" else "garage"
        "lock" -> "lock"
        "light" -> "lightbulb"
        "scene", "script" -> "scenes"
        "switch" -> "switch"
        "alarm_control_panel" -> "shield-check"
        "binary_sensor" -> when (item.deviceClass) {
            "garage_door" -> "garage"
            "lock" -> "lock"
            "door", "opening" -> "gate"
            else -> "sensor"
        }
        "sensor" -> "sensor"
        else -> "house"
    }
    return when (symbol) {
        "favorites" -> R.drawable.ic_auto_favorites
        "scenes" -> R.drawable.ic_auto_scenes
        "status" -> R.drawable.ic_auto_status
        "lock" -> if (item?.state == "unlocked" || open) R.drawable.ic_auto_unlocked else R.drawable.ic_auto_lock
        "lightbulb", "porch" -> R.drawable.ic_auto_light
        "trees" -> R.drawable.ic_auto_trees
        "waves" -> R.drawable.ic_auto_waves
        "shield-check" -> R.drawable.ic_auto_shield
        "car-front" -> R.drawable.ic_auto_car
        "sun" -> R.drawable.ic_auto_sun
        "moon" -> R.drawable.ic_auto_moon
        "garage" -> if (open) R.drawable.ic_auto_garage_open else R.drawable.ic_auto_garage
        "gate" -> if (open) R.drawable.ic_auto_gate_open else R.drawable.ic_auto_gate
        "arrive" -> R.drawable.ic_auto_arrive
        "leave" -> R.drawable.ic_auto_leave
        "off" -> R.drawable.ic_auto_off
        "switch" -> R.drawable.ic_auto_switch
        "sensor" -> R.drawable.ic_auto_sensor
        else -> R.drawable.ic_auto_house
    }
}

private fun AutoItem.color() = when {
    !available -> CarColor.DEFAULT
    state == "triggered" -> CarColor.RED
    state in setOf("on", "open", "opening", "closing", "unlocked") -> CarColor.YELLOW
    action == "run" -> CarColor.GREEN
    else -> CarColor.BLUE
}

/** All UI is rendered by the car host. Layout labels stay fixed as the secondary state changes. */
internal class CarTemplates(
    private val context: Context, private val api: Int, private val listLimit: Int, private val gridLimit: Int,
) {
    private fun icon(@DrawableRes id: Int, color: CarColor = CarColor.DEFAULT) =
        CarIcon.Builder(IconCompat.createWithResource(context, id)).setTint(color).build()

    private fun button(text: String, click: () -> Unit) =
        Action.Builder().setTitle(text).setOnClickListener { click() }.build()

    fun notice(message: String, back: Boolean, retry: (() -> Unit)? = null): Template =
        MessageTemplate.Builder(message).setTitle("SmartQasa View")
            .setHeaderAction(if (back) Action.BACK else Action.APP_ICON).apply {
                if (retry != null) addAction(button("Refresh", retry))
            }.build()

    fun confirmation(item: AutoItem, cancel: () -> Unit, confirm: () -> Unit): Template {
        val verb = item.verb()
        return MessageTemplate.Builder("$verb ${item.label}?").setHeaderAction(Action.BACK)
            .setTitle("Confirm action").addAction(button("Cancel", cancel)).addAction(button(verb, confirm)).build()
    }

    fun loading(back: Boolean): Template {
        if (api >= 6 && !back) return TabTemplate.Builder(object : TabTemplate.TabCallback {})
            .setLoading(true).setHeaderAction(Action.APP_ICON).build()
        return ListTemplate.Builder().setLoading(true).setTitle("SmartQasa View")
            .setHeaderAction(if (back) Action.BACK else Action.APP_ICON).build()
    }

    fun browse(layout: AutoLayout, page: CarPage, selected: Int, pending: CarTarget?,
        select: (Int) -> Unit, navigate: (CarPage) -> Unit, tap: (CarTarget) -> Unit): Template {
        val tabs = layout.tabs
        if (listLimit < 2 && api < 6 || maxOf(listLimit, gridLimit) < 2)
            return notice("This car cannot show the controls.", page != CarPage())
        if (page.group != null) {
            val tab = tabs.getOrNull(page.group) ?: return notice("Controls changed. Go back to refresh.", true)
            return items(tab, page.group, page.offset, false, pending, navigate, tap)
        }
        // Hosts before API 6 use one list of groups. Going back restores the host's template budget.
        if (api < 6 || tabs.size !in 2..4) {
            val rows = ItemList.Builder()
            val end = endIndex(page.offset, tabs.size, listLimit)
            for (i in page.offset until end) {
                val tab = tabs[i]
                rows.addItem(Row.Builder().setTitle(tab.title).setImage(icon(carSymbol(tab.icon)))
                    .setBrowsable(true).setOnClickListener { navigate(CarPage(i)) }.build())
            }
            if (end < tabs.size) rows.addItem(moreRow { navigate(CarPage(offset = end)) })
            return ListTemplate.Builder().setTitle("SmartQasa View")
                .setHeaderAction(if (page.offset == 0) Action.APP_ICON else Action.BACK)
                .setSingleList(rows.build()).build()
        }
        val active = selected.coerceIn(tabs.indices)
        val template = TabTemplate.Builder(object : TabTemplate.TabCallback {
            override fun onTabSelected(tabContentId: String) {
                tabContentId.toIntOrNull()?.takeIf { it in tabs.indices }?.let(select)
            }
        }).setHeaderAction(Action.APP_ICON)
        tabs.forEachIndexed { i, tab ->
            template.addTab(Tab.Builder().setContentId(i.toString()).setTitle(tab.title)
                .setIcon(icon(carSymbol(tab.icon))).build())
        }
        val content = items(tabs[active], active, 0, true, pending, navigate, tap)
        return template.setActiveTabContentId(active.toString())
            .setTabContents(TabContents.Builder(content).build()).build()
    }

    // The library's baseline is six for both formats. Reserve a slot on narrower hosts.
    private fun endIndex(start: Int, total: Int, limit: Int) =
        if (total - start > limit) start + limit - 1 else total

    private fun moreRow(more: () -> Unit) = Row.Builder().setTitle("More")
        .setImage(icon(R.drawable.ic_auto_more)).setBrowsable(true).setOnClickListener { more() }.build()

    private fun items(tab: AutoTab, index: Int, offset: Int, embedded: Boolean, pending: CarTarget?,
        navigate: (CarPage) -> Unit, tap: (CarTarget) -> Unit): Template {
        if (offset >= tab.items.size) {
            val message = MessageTemplate.Builder("No controls in this group.")
            if (!embedded) message.setHeaderAction(Action.BACK).setTitle(tab.title)
            return message.build()
        }
        val count = tab.items.size - offset
        val grid = if (tab.mode == "grid") count <= gridLimit || gridLimit >= listLimit
            else count > listLimit && gridLimit > listLimit
        val end = endIndex(offset, tab.items.size, if (grid) gridLimit else listLimit)
        val rows = ItemList.Builder()
        for (i in offset until end) {
            val target = CarTarget(index, i)
            val item = tab.items[i]
            val image = icon(carSymbol(item.icon, item), item.color())
            val value = when {
                pending == target -> "Sending…"
                !item.available -> "Unavailable"
                else -> item.display
            }
            val enabled = pending == null && item.available && item.actionable
            if (grid) {
                val cell = GridItem.Builder().setTitle(item.label).setText(value).setImage(image, GridItem.IMAGE_TYPE_ICON)
                if (enabled) cell.setOnClickListener { tap(target) }
                rows.addItem(cell.build())
            } else {
                val row = Row.Builder().setTitle(item.label).addText(value).setImage(image)
                if (enabled) row.setOnClickListener { tap(target) }
                rows.addItem(row.build())
            }
        }
        if (end < tab.items.size) {
            val more = { navigate(CarPage(index, end)) }
            if (grid) rows.addItem(GridItem.Builder().setTitle("More")
                .setImage(icon(R.drawable.ic_auto_more)).setOnClickListener { more() }.build())
            else rows.addItem(moreRow(more))
        }
        return if (grid) GridTemplate.Builder().setSingleList(rows.build()).apply {
            if (!embedded) setHeaderAction(Action.BACK).setTitle(tab.title)
        }.build() else ListTemplate.Builder().setSingleList(rows.build()).apply {
            if (!embedded) setHeaderAction(Action.BACK).setTitle(tab.title)
        }.build()
    }
}
