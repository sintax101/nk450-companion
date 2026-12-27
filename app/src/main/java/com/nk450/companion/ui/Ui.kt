// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

object Ink {
    val back = Color.rgb(16, 24, 32); val card = Color.rgb(28, 39, 50); val button = Color.rgb(45, 58, 70)
    val blue = Color.rgb(0, 100, 215); val soft = Color.rgb(170, 185, 197); val accent = Color.rgb(37, 199, 217); val warn = Color.rgb(255, 170, 70)
}

fun Activity.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
fun Activity.toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

/** A scrolling column with large, glove friendly controls. */
@SuppressLint("ViewConstructor", "UseSwitchCompatOrMaterialCode")
class Page(private val a: Activity) : ScrollView(a) {
    val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(16), a.dp(12), a.dp(16), a.dp(24)) }
    init { isFillViewport = true; addView(col) }

    fun label(size: Float = 16f, color: Int = Color.WHITE, text: String = "") = TextView(a).apply {
        textSize = size; setTextColor(color); setPadding(0, a.dp(5), 0, a.dp(5)); this.text = text; col.addView(this)
    }
    fun title(t: String) = label(26f, text = t).apply { typeface = Typeface.DEFAULT_BOLD }
    fun heading(t: String) = label(13f, Ink.soft, t.uppercase()).apply { setPadding(0, a.dp(20), 0, a.dp(4)) }
    fun button(text: String, main: Boolean = false, action: () -> Unit): Button = a.bigButton(text, main, action).also { col.addView(it) }
    fun pair(one: String, two: String, first: () -> Unit, second: () -> Unit) {
        val row = LinearLayout(a)
        for ((t, f) in listOf(one to first, two to second)) row.addView(a.bigButton(t, false, f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(row)
    }
    fun switch(text: String, on: Boolean, change: (Boolean) -> Unit) = Switch(a).apply {
        this.text = text; textSize = 16f; setTextColor(Color.WHITE); minHeight = a.dp(52); isChecked = on
        setOnCheckedChangeListener { _, v -> change(v) }; col.addView(this)
    }
    /** A box with a bold line and smaller text. */
    fun card(head: String, body: String, headColor: Int = Color.WHITE, tap: (() -> Unit)? = null): View {
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12))
            background = GradientDrawable().apply { setColor(Ink.card); cornerRadius = a.dp(12).toFloat() }
            if (tap != null) setOnClickListener { tap() }
        }
        box.addView(TextView(a).apply { text = head; textSize = 18f; setTextColor(headColor); typeface = Typeface.DEFAULT_BOLD })
        if (body.isNotEmpty()) box.addView(TextView(a).apply { text = body; textSize = 15f; setTextColor(Ink.soft); setPadding(0, a.dp(4), 0, 0) })
        col.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(8) })
        return box
    }
}

fun Activity.bigButton(text: String, main: Boolean, action: () -> Unit) = Button(this).apply {
    this.text = text; isAllCaps = false; textSize = 17f; minHeight = dp(56); setTextColor(Color.WHITE)
    backgroundTintList = ColorStateList.valueOf(if (main) Ink.blue else Ink.button); setOnClickListener { action() }
}

/** One input of a form. */
class Field(val label: String, val value: String = "", val number: Boolean = true)

/**
 * Asks for a few values. [done] returns a problem to show, or null when everything is fine. The form
 * stays open while there is a problem, so nothing has to be typed twice.
 */
fun Activity.form(title: String, fields: List<Field>, check: String? = null, checked: Boolean = true, note: String? = null,
                  done: (List<String>, Boolean) -> String?): AlertDialog {
    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0) }
    if (note != null) col.addView(TextView(this).apply { text = note; textSize = 14f; setTextColor(Ink.soft) })
    val inputs = fields.map { f ->
        col.addView(TextView(this).apply { text = f.label; textSize = 14f; setTextColor(Ink.soft); setPadding(0, dp(10), 0, 0) })
        EditText(this).apply {
            setText(f.value); setSelectAllOnFocus(true); setSingleLine(); minHeight = dp(48); contentDescription = f.label
            inputType = if (f.number) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            col.addView(this)
        }
    }
    val box = check?.let { CheckBox(this).apply { text = it; textSize = 16f; isChecked = checked; minHeight = dp(48); col.addView(this) } }
    val dialog = AlertDialog.Builder(this).setTitle(title).setView(ScrollView(this).apply { addView(col) })
        .setPositiveButton("Save", null).setNegativeButton("Cancel", null).show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val problem = done(inputs.map { it.text.toString().trim() }, box?.isChecked ?: false)
        if (problem == null) dialog.dismiss() else toast(problem)
    }
    return dialog
}

fun Activity.ask(title: String, message: String, yes: String, action: () -> Unit): AlertDialog =
    AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton(yes) { _, _ -> action() }.setNegativeButton("Cancel", null).show()

fun Activity.tabBar(names: List<String>, choose: (Int) -> Unit): Pair<LinearLayout, (Int) -> Unit> {
    val bar = LinearLayout(this).apply { setBackgroundColor(Ink.card) }
    val tabs = names.mapIndexed { i, n ->
        TextView(this).apply {
            text = n; textSize = 16f; gravity = Gravity.CENTER; minHeight = dp(60); typeface = Typeface.DEFAULT_BOLD; isClickable = true
            setOnClickListener { choose(i) }
            bar.addView(this, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
    }
    return bar to { on -> tabs.forEachIndexed { i, t -> t.setTextColor(if (i == on) Ink.accent else Ink.soft); t.isSelected = i == on } }
}
