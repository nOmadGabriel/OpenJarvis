package app.assistente

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
import android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/** Peças visuais compartilhadas: letras, cartões e botões arredondados do tema, na cor escolhida. */
class Ui(val context: Context, val skin: Skin, color: Int) {
    constructor(context: Context, prefs: Prefs) : this(context, prefs.skin, prefs.color)

    val accent = Palette.readable(color, skin.light)

    /** Destaque legível sobre o papel. */
    val inkAccent = skin.inkAccent ?: accent
    private val density = context.resources.displayMetrics.density
    private val fonts = HashMap<Int, Typeface>()

    fun dialog() =
        AlertDialog.Builder(context, if (skin.light) android.R.style.Theme_Material_Light_Dialog_Alert else 0)

    /** Fundo da janela e, no tema claro, ícones do sistema escuros. */
    fun tintBars(window: Window) {
        window.setBackgroundDrawable(ColorDrawable(skin.background))
        val dark = APPEARANCE_LIGHT_STATUS_BARS or APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (skin.light) dark else 0, dark)
    }

    fun dp(value: Int) = (value * density + 0.5f).toInt()

    fun font(weight: Int): Typeface = fonts.getOrPut(weight) {
        Typeface.Builder(context.assets, skin.font)
            .setFontVariationSettings("'wght' $weight").setWeight(weight).build() ?: Typeface.DEFAULT
    }

    fun titleFont(weight: Int = 800): Typeface =
        if (skin.titleFont == null) font(weight) else title

    private val title: Typeface by lazy {
        // A Macondo tem um peso só; a Grandstander é variável.
        if (skin != Skin.CLINIC) return@lazy Typeface.createFromAsset(context.assets, skin.titleFont)
        Typeface.Builder(context.assets, skin.titleFont!!).setFontVariationSettings("'wght' 600").setWeight(600).build()
            ?: Typeface.DEFAULT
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
        background = shape(skin.card, 28)
        setPadding(dp(20), dp(18), dp(20), dp(18))
    }

    /** Cartão para o que se lê: conversa, agenda e histórico. */
    fun paper(gap: Int = 8) = card(gap).apply {
        background = paperShape()
        if (skin == Skin.OWL) setPadding(dp(24), dp(20), dp(24), dp(20))
    }

    /** Papel da conversa: no consultório é um bloco de anotações, com espiral no alto. */
    fun note(gap: Int = 8) = paper(gap).apply {
        if (skin != Skin.CLINIC) return@apply
        background = notepad()
        setPadding(dp(20), dp(30), dp(20), dp(18))
    }

    fun notepad(): Drawable = if (skin == Skin.CLINIC) Notepad(shape(skin.paper, 28), skin.soft, density) else paperShape()

    /** No tema da coruja, pergaminho com um fio por dentro da borda. */
    fun paperShape(): Drawable {
        val sheet = shape(skin.paper, 28)
        if (skin != Skin.OWL) return sheet
        val edge = shape(Color.TRANSPARENT, 20).apply { setStroke(dp(1), 0xFF8C9A6C.toInt()) }
        return LayerDrawable(arrayOf(sheet, edge)).apply { setLayerInset(1, dp(8), dp(8), dp(8), dp(8)) }
    }

    fun text(value: String, size: Float = 16f, weight: Int = 400, color: Int = skin.text) =
        TextView(context).apply {
            text = value
            textSize = size
            typeface = font(weight)
            fontFeatureSettings = "lnum"
            setTextColor(color)
            includeFontPadding = false
            setLineSpacing(dp(3).toFloat(), 1f)
        }

    fun centered(value: String, size: Float = 16f, weight: Int = 400, color: Int = skin.text) =
        text(value, size, weight, color).apply { gravity = Gravity.CENTER }

    fun heading(value: String, size: Float = 28f, color: Int = skin.text) = text(value, if (skin == Skin.OWL) size * 1.15f else size, 800, color).apply {
        typeface = titleFont()
        isAccessibilityHeading = true
    }

    fun button(
        label: String, fill: Int = skin.raised, ink: Int = skin.text, height: Int = 52, action: () -> Unit,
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
        button(label, accent, skin.onAccent, 60, action).apply { typeface = font(800) }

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
        ColorStateList.valueOf(if (skin.light) Color.argb(40, 0, 0, 0) else Color.argb(60, 255, 255, 255)), shape(fill, radius), shape(Color.WHITE, radius),
    )

    @SuppressLint("UseSwitchCompatOrMaterialCode") // Sem AndroidX: o componente do sistema basta.
    fun toggle(title: String, note: String, checked: Boolean, ink: Int? = null, change: (Boolean) -> Unit): View {
        val switch = Switch(context).apply {
            isChecked = checked
            contentDescription = title
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            trackTintList = ColorStateList(states, intArrayOf(accent, skin.soft))
            thumbTintList = ColorStateList(states, intArrayOf(accent, skin.text))
            minimumHeight = dp(48)
            setOnCheckedChangeListener { _, value -> change(value) }
        }
        return row(12).apply {
            addView(
                column().apply {
                    addView(text(title, 16f, 700, ink ?: skin.text))
                    addView(text(note, 14f, color = ink ?: skin.soft))
                },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
            )
            addView(switch)
            setOnClickListener { switch.toggle() }
        }
    }

    fun wide(height: Int = WRAP_CONTENT, weight: Float = 0f) = LinearLayout.LayoutParams(MATCH_PARENT, height, weight)
}
