package app.assistente

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/** Peças visuais compartilhadas: letra Nunito, cartões e botões arredondados na cor escolhida. */
class Ui(val context: Context, color: Int) {
    val accent = Palette.readable(color)
    private val density = context.resources.displayMetrics.density
    private val fonts = HashMap<Int, Typeface>()

    fun dp(value: Int) = (value * density + 0.5f).toInt()

    fun font(weight: Int): Typeface = fonts.getOrPut(weight) {
        Typeface.Builder(context.assets, "nunito.ttf")
            .setFontVariationSettings("'wght' $weight").setWeight(weight).build() ?: Typeface.DEFAULT
    }

    fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    fun column(gap: Int = 0) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        spacing(gap)
    }

    fun row(gap: Int = 0) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        spacing(gap)
    }

    private fun LinearLayout.spacing(gap: Int) {
        if (gap == 0) return
        dividerDrawable = GradientDrawable().apply { setSize(dp(gap), dp(gap)) }
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
    }

    fun card(gap: Int = 8) = column(gap).apply {
        background = shape(Palette.CARD, 28)
        setPadding(dp(20), dp(18), dp(20), dp(18))
    }

    fun text(value: String, size: Float = 16f, weight: Int = 400, color: Int = Palette.TEXT) =
        TextView(context).apply {
            text = value
            textSize = size
            typeface = font(weight)
            setTextColor(color)
            includeFontPadding = false
            setLineSpacing(dp(3).toFloat(), 1f)
        }

    fun centered(value: String, size: Float = 16f, weight: Int = 400, color: Int = Palette.TEXT) =
        text(value, size, weight, color).apply { gravity = Gravity.CENTER }

    fun heading(value: String, size: Float = 28f) = text(value, size, 800).apply { isAccessibilityHeading = true }

    fun button(
        label: String, fill: Int = Palette.RAISED, ink: Int = Palette.TEXT, height: Int = 52, action: () -> Unit,
    ) = Button(context).apply {
        text = label
        textSize = 16f
        typeface = font(700)
        isAllCaps = false
        stateListAnimator = null
        minHeight = 0
        minimumHeight = dp(height)
        setPadding(dp(18), dp(8), dp(18), dp(8))
        setTextColor(ink)
        background = pressable(fill, height / 2)
        setOnClickListener { action() }
    }

    fun primary(label: String, action: () -> Unit) =
        button(label, accent, Palette.BACKGROUND, 60, action).apply { typeface = font(800) }

    fun iconButton(icon: Int, label: String, size: Int, fill: Int, ink: Int, action: () -> Unit) =
        ImageButton(context).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(ink)
            contentDescription = label
            background = pressable(fill, size / 2)
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
            setOnClickListener { action() }
        }

    fun pressable(fill: Int, radius: Int) = RippleDrawable(
        ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), shape(fill, radius), shape(Color.WHITE, radius),
    )

    @SuppressLint("UseSwitchCompatOrMaterialCode") // Sem AndroidX: o componente do sistema basta.
    fun toggle(title: String, note: String, checked: Boolean, change: (Boolean) -> Unit): View {
        val switch = Switch(context).apply {
            isChecked = checked
            contentDescription = title
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            trackTintList = ColorStateList(states, intArrayOf(accent, Palette.SOFT))
            thumbTintList = ColorStateList(states, intArrayOf(accent, Palette.TEXT))
            minimumHeight = dp(48)
            setOnCheckedChangeListener { _, value -> change(value) }
        }
        return row(12).apply {
            addView(
                column().apply {
                    addView(text(title, 16f, 700))
                    addView(text(note, 14f, color = Palette.SOFT))
                },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
            )
            addView(switch)
            setOnClickListener { switch.toggle() }
        }
    }

    fun wide(height: Int = WRAP_CONTENT, weight: Float = 0f) = LinearLayout.LayoutParams(MATCH_PARENT, height, weight)
}
