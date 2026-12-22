package com.smartqasa.view.connection

import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.Space
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.radiobutton.MaterialRadioButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.smartqasa.view.R
import com.smartqasa.view.databinding.ModeChoiceBinding
import com.smartqasa.view.databinding.SetupPageBinding
import com.smartqasa.view.fitScreen

/** Each step owns its views. Hidden steps and their controls never enter the accessibility tree. */
internal class Page(private val activity: AppCompatActivity, title: Int, back: (() -> Unit)? = null) {
    private val ui = SetupPageBinding.inflate(activity.layoutInflater)
    private val body = ui.body
    private val density = activity.resources.displayMetrics.density
    private var anchorAction = false
    private fun dp(value: Int) = (density * value).toInt()
    private fun View.add(margin: Int, parent: LinearLayout = body) {
        parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(margin) })
    }

    init {
        heading(title)
        val art = when (title) {
            R.string.welcome -> R.drawable.ic_roof
            R.string.local_title -> R.drawable.setup_home
            R.string.device_title -> R.drawable.setup_name
            R.string.share_title, R.string.background_title -> R.drawable.setup_location
            R.string.security_title, R.string.network_title -> R.drawable.setup_security
            else -> null
        }
        if (back != null) {
            body.gravity = Gravity.TOP
            body.setPadding(dp(16), dp(4), dp(16), dp(16))
            body.removeView(ui.illustration)
            body.removeView(ui.heading)
            val bar = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(60)
                addView(ImageButton(activity, null, android.R.attr.borderlessButtonStyle).apply {
                    id = R.id.back
                    setImageResource(R.drawable.ic_settings_back)
                    contentDescription = activity.getString(R.string.go_back)
                    setOnClickListener { back() }
                }, dp(48), dp(48))
                ui.heading.gravity = Gravity.START
                ui.heading.textSize = 21f
                addView(ui.heading, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
            }
            bar.add(0)
            body.addView(View(activity).apply { setBackgroundColor(activity.getColor(R.color.line)) }, -1, 1)
        } else if (art != null) {
            anchorAction = true
            ui.topSpace.visibility = View.INVISIBLE
            ui.illustration.apply {
                setImageResource(art)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                val size = dp(if (title == R.string.welcome) 144 else 100)
                layoutParams = layoutParams.apply { width = size; height = size }
            }
        }
        ViewCompat.setAccessibilityHeading(ui.heading, true)
        activity.fitScreen(ui.root)
    }

    fun heading(title: Int) = ui.heading.setText(title)

    fun choice(id: Int, icon: Int, label: Int, explanation: Int, selected: Boolean, action: () -> Unit) {
        val row = ModeChoiceBinding.inflate(activity.layoutInflater, body, false)
        row.title.setText(label)
        row.detail.setText(explanation)
        row.icon.setImageResource(icon)
        row.root.id = id
        row.root.contentDescription = activity.getString(label) + ". " + activity.getString(explanation)
        row.root.isSelected = selected
        if (selected) {
            row.root.strokeColor = activity.getColor(R.color.accent)
            row.root.setCardBackgroundColor(activity.getColor(R.color.raised))
        }
        row.root.setOnClickListener { action() }
        body.addView(row.root)
    }

    fun copy(text: CharSequence, color: Int = R.color.secondary_text) = TextView(activity).apply {
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
        setTextColor(activity.getColor(color))
        gravity = if (body.gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.TOP) Gravity.START else Gravity.CENTER
        this.text = text
        add(14)
    }

    fun progress() = ProgressBar(activity).apply { add(20) }

    fun serverAddress(origin: String) = TextView(activity).apply {
        id = R.id.httpServer
        text = origin
        textDirection = View.TEXT_DIRECTION_LTR
        gravity = if (body.gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.TOP) Gravity.START else Gravity.CENTER
        setTextColor(activity.getColor(R.color.ink))
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        textSize = 17f
        breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
        hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        add(12)
    }

    fun securityLevels(selected: HttpSecurity?) = RadioGroup(activity).apply {
        orientation = RadioGroup.VERTICAL
        isSaveEnabled = false
        fun option(viewId: Int, title: Int, detail: Int) {
            addView(MaterialRadioButton(activity).apply {
                id = viewId
                isSaveEnabled = false
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
                setTextColor(activity.getColor(R.color.ink))
                setBackgroundResource(R.drawable.security_choice)
                setPaddingRelative(dp(10), dp(14), dp(14), dp(14))
                text = buildSpannedString {
                    bold { append(activity.getString(title)) }
                    append('\n')
                    append(activity.getString(detail))
                }
            }, RadioGroup.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        option(R.id.mostSecure, R.string.most_secure, R.string.most_secure_detail)
        option(R.id.lessSecure, R.string.less_secure, R.string.less_secure_detail)
        when (selected) {
            HttpSecurity.MOST_SECURE -> check(R.id.mostSecure)
            HttpSecurity.LESS_SECURE -> check(R.id.lessSecure)
            null -> Unit
        }
        add(12)
    }

    fun checkReports(enabled: Boolean) = checkOption(R.id.reports, activity.getString(R.string.reports), enabled)

    fun switchOption(fieldId: Int, label: Int, enabled: Boolean) = MaterialSwitch(activity).apply {
        id = fieldId
        setText(label)
        textSize = 17f
        setTextColor(activity.getColor(R.color.ink))
        minimumHeight = dp(56)
        switchPadding = dp(12)
        isChecked = enabled
        add(10)
    }

    fun checkOption(fieldId: Int, label: String, enabled: Boolean) =
        com.google.android.material.checkbox.MaterialCheckBox(activity).apply {
            id = fieldId
            text = label
            isChecked = enabled
            add(12)
        }
    fun results() = LinearLayout(activity).apply {
        id = R.id.homes
        orientation = LinearLayout.VERTICAL
        add(4)
    }

    fun action(id: Int, label: Int, primary: Boolean = false, action: () -> Unit): MaterialButton {
        if (primary && anchorAction) {
            body.addView(Space(activity), LinearLayout.LayoutParams(-1, 0, 1f))
            anchorAction = false
        }
        return button(id, activity.getString(label), primary, body, action)
    }

    fun button(id: Int, label: String, primary: Boolean, parent: LinearLayout = body, action: () -> Unit) =
        MaterialButton(activity, null, if (primary) com.google.android.material.R.attr.materialButtonStyle
            else com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            this.id = id
            text = label
            isAllCaps = false
            minimumHeight = dp(58)
            setOnClickListener { action() }
            add(if (primary) 20 else 8, parent)
        }

    fun link(id: Int, label: Int, action: () -> Unit) =
        MaterialButton(activity, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            this.id = id
            text = activity.getString(label)
            backgroundTintList = android.content.res.ColorStateList.valueOf(activity.getColor(R.color.canvas))
            setTextColor(activity.getColor(R.color.accent))
            minimumHeight = dp(48)
            isAllCaps = false
            setOnClickListener { action() }
            add(4)
        }

    fun input(fieldId: Int, label: Int, value: String, url: Boolean, update: (String) -> Unit): TextInputLayout {
        val layout = TextInputLayout(activity, null, com.google.android.material.R.attr.textInputStyle)
        if (url) layout.id = R.id.addressLayout
        layout.hint = activity.getString(label)
        layout.boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        layout.endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
        val field = TextInputEditText(layout.context).apply {
            id = fieldId
            inputType = if (url) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS else InputType.TYPE_CLASS_TEXT
            isSingleLine = true
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            filters = arrayOf(InputFilter.LengthFilter(if (url) 2048 else 60))
            setText(value)
            doAfterTextChanged {
                layout.error = null
                update(it.toString())
            }
        }
        layout.addView(field, LinearLayout.LayoutParams(-1, -2))
        layout.add(20)
        return layout
    }
}
