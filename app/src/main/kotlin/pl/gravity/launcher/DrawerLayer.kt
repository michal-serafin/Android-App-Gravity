package pl.gravity.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

fun normText(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")
        .replace('ł', 'l').replace('Ł', 'L')
        .lowercase()
        .trim()

/** szklane elementy szuflady (wyspa, lupa, pole wyszukiwania, przyciski) */
private const val GLASS_FILL = 0x38FFFFFF
private const val GLASS_EDGE = 0x33FFFFFF

/** Zawartość jednego miejsca na pasku kolorów: kropka koloru albo (ALL) 2×3 kolorowe kropki jak w POCO. */
class ColorDotView(ctx: Context, val group: Int) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val d = resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        if (group == ColorGroup.ALL) {
            val step = 6.2f * d
            val r = 2.0f * d
            for (row in 0..1) for (col in 0..2) {
                paint.color = GRID[row * 3 + col]
                canvas.drawCircle(cx + (col - 1) * step, cy + (row - 0.5f) * step, r, paint)
            }
        } else {
            paint.color = SWATCH[group]
            canvas.drawCircle(cx, cy, 4f * d, paint)
        }
    }

    companion object {
        /** kolory kropek jak na pasku POCO */
        val SWATCH = intArrayOf(
            0xFFE8473F.toInt(), 0xFFF2C230.toInt(), 0xFF3DBB6B.toInt(),
            0xFF3C7BF0.toInt(), 0xFF9B5CF0.toInt(), 0xFF8E8E96.toInt(),
        )
        private val GRID = intArrayOf(
            0xFFE8473F.toInt(), 0xFFF2C230.toInt(), 0xFF3DBB6B.toInt(),
            0xFF3C7BF0.toInt(), 0xFF9B5CF0.toInt(), 0xFF8E8E96.toInt(),
        )
    }
}

/**
 * Szuflada nad pulpitem w stylu POCO / HyperOS:
 *  - u góry „Wszystkie aplikacje” i okrągły przycisk ustawień szuflady,
 *  - kosz z fizyką (wszystkie aplikacje ragdollują),
 *  - na dole „wyspa”: [wszystkie][czerwony][żółty][zielony][niebieski][fioletowy][szary] + osobna okrągła lupa,
 *  - lupa: pole wyszukiwania na dole (jedzie z klawiaturą), krzyżyk w prawym górnym rogu,
 *    a zanim coś wpiszesz – najczęściej używane aplikacje.
 */
class DrawerLayer(ctx: Context, sim: Simulation, private val host: Host) : FrameLayout(ctx) {

    interface Host : BasketView.Host {
        fun onSearchLaunch(app: AppEntry)
        fun onDrawerSettings()
        /** klucze najczęściej używanych aplikacji (puste = brak sugestii) */
        fun suggestionKeys(): List<String>
        val colorAnimations: Boolean
    }

    private val d = resources.displayMetrics.density
    private fun px(v: Float) = (v * d).toInt()

    val basket = BasketView(ctx, sim, host)

    private val title = TextView(ctx)
    private val gearBtn = ImageView(ctx)
    private val closeBtn = ImageView(ctx)

    private val island = LinearLayout(ctx)          // pigułka + lupa
    private val pill = FrameLayout(ctx)
    private val highlight = View(ctx)
    private val dotsRow = LinearLayout(ctx)
    private val lensBtn = ImageView(ctx)
    private val dots = ArrayList<ColorDotView>()

    private val searchBox = LinearLayout(ctx)
    private val search = EditText(ctx)
    private val clearBtn = ImageView(ctx)

    private val slotW = 48f * d
    private val pillPad = 5f * d
    private val islandH = px(56f)
    private val fieldH = px(46f)

    var colorFilter = ColorGroup.ALL
        private set
    var searchActive = false
        private set
    private var query = ""
    var progress = 0f
        private set
    private var bottomOffset = 0f
    private var topInset = 0f
    private var selectedSlot = 0

    /** przyciemnienie z lekką niebieską poświatą, wygaszane razem z otwieraniem szuflady */
    private val backdrop = Glass.backdrop(ctx, 0x96000000.toInt()).also { it.alpha = 0 }

    init {
        background = backdrop
        addView(basket, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // ---------- nagłówek
        title.apply {
            text = ctx.tr("All apps", "Wszystkie aplikacje")
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            letterSpacing = -0.01f
            setShadowLayer(8f * d, 0f, 1f * d, 0x40000000)
            gravity = Gravity.CENTER
        }
        addView(title, LayoutParams(LayoutParams.MATCH_PARENT, px(40f), Gravity.TOP))

        gearBtn.apply {
            setImageResource(R.drawable.ic_gear)
            background = glassCircle()
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = ctx.tr("App drawer settings", "Ustawienia szuflady")
            setOnClickListener { host.onDrawerSettings() }
        }
        addView(gearBtn, LayoutParams(px(40f), px(40f), Gravity.TOP or Gravity.END).apply { rightMargin = px(30f) })

        closeBtn.apply {
            setImageResource(R.drawable.ic_close)
            background = glassCircle()
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = ctx.tr("Close search", "Zamknij wyszukiwanie")
            visibility = View.INVISIBLE
            setOnClickListener { closeSearch() }
        }
        addView(closeBtn, LayoutParams(px(44f), px(44f), Gravity.TOP or Gravity.END).apply { rightMargin = px(24f) })

        // ---------- wyspa z kolorami
        island.orientation = LinearLayout.HORIZONTAL
        island.gravity = Gravity.CENTER_VERTICAL
        island.clipChildren = false

        pill.background = pillBg()
        pill.clipChildren = false
        highlight.background = circle(Color.WHITE)
        pill.addView(highlight, LayoutParams(px(42f), px(42f), Gravity.CENTER_VERTICAL))
        dotsRow.orientation = LinearLayout.HORIZONTAL
        dotsRow.gravity = Gravity.CENTER_VERTICAL
        val groups = intArrayOf(ColorGroup.ALL, ColorGroup.RED, ColorGroup.YELLOW, ColorGroup.GREEN, ColorGroup.BLUE, ColorGroup.PURPLE, ColorGroup.GRAY)
        for ((slot, g) in groups.withIndex()) {
            val dot = ColorDotView(ctx, g)
            dot.contentDescription = if (Lang.isPolish(ctx)) GROUP_NAMES[g + 1] else GROUP_NAMES_EN[g + 1]
            dot.setOnClickListener {
                Haptics.tick(context, 0.6f)
                selectColor(g, slot)
            }
            dots += dot
            dotsRow.addView(dot, LinearLayout.LayoutParams(slotW.toInt(), LinearLayout.LayoutParams.MATCH_PARENT))
        }
        pill.addView(dotsRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply {
            leftMargin = pillPad.toInt(); rightMargin = pillPad.toInt()
        })
        island.addView(pill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, islandH))

        lensBtn.apply {
            setImageResource(R.drawable.ic_search)
            background = glassCircle()
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = ctx.tr("Search", "Szukaj")
            setOnClickListener { openSearch() }
        }
        island.addView(lensBtn, LinearLayout.LayoutParams(islandH, islandH).apply { leftMargin = px(16f) })
        addView(island, LayoutParams(LayoutParams.WRAP_CONTENT, islandH, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))

        // ---------- pole wyszukiwania (na dole)
        searchBox.orientation = LinearLayout.HORIZONTAL
        searchBox.gravity = Gravity.CENTER_VERTICAL
        searchBox.background = GradientDrawable().apply {
            cornerRadius = fieldH / 2f
            setColor(GLASS_FILL)
            setStroke(px(1f), GLASS_EDGE)
        }
        searchBox.visibility = View.INVISIBLE
        val lens2 = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_search)
            scaleType = ImageView.ScaleType.CENTER
        }
        searchBox.addView(lens2, LinearLayout.LayoutParams(px(46f), LinearLayout.LayoutParams.MATCH_PARENT))
        search.apply {
            background = null
            hint = ctx.tr("Search for apps", "Szukaj aplikacji")
            setHintTextColor(0xB3FFFFFF.toInt())
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setPadding(0, 0, 0, 0)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    query = normText(s?.toString().orEmpty())
                    clearBtn.visibility = if (query.isEmpty()) View.INVISIBLE else View.VISIBLE
                    applyFilter()
                }
            })
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    basket.visibleApps().firstOrNull()?.let { host.onSearchLaunch(it) }
                    true
                } else false
            }
        }
        searchBox.addView(search, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        clearBtn.apply {
            setImageResource(R.drawable.ic_close)
            background = circle(0x33FFFFFF)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(px(6f), px(6f), px(6f), px(6f))
            visibility = View.INVISIBLE
            contentDescription = ctx.tr("Clear", "Wyczyść")
            setOnClickListener { search.setText("") }
        }
        searchBox.addView(clearBtn, LinearLayout.LayoutParams(px(24f), px(24f)).apply { rightMargin = px(12f); leftMargin = px(6f) })
        addView(searchBox, LayoutParams(LayoutParams.MATCH_PARENT, fieldH, Gravity.BOTTOM).apply {
            leftMargin = px(40f); rightMargin = px(40f)
        })

        setOnApplyWindowInsetsListener { _, insets ->
            applyInsets(insets)
            insets
        }
        // płynne podążanie pola za wysuwaną klawiaturą
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                override fun onProgress(insets: WindowInsets, runningAnimations: MutableList<WindowInsetsAnimation>): WindowInsets {
                    applyInsets(insets)
                    return insets
                }
            })
        }
        isClickable = true   // dotyk nie przechodzi na pulpit pod spodem
        post { moveHighlight(0, false) }
    }

    private fun circle(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun pillBg() = GradientDrawable().apply {
        cornerRadius = islandH / 2f
        setColor(GLASS_FILL)
        setStroke(px(1f), GLASS_EDGE)
    }

    /** okrągły szklany przycisk: półprzezroczyste wypełnienie i cienka jasna obwódka, jak wyspa */
    private fun glassCircle() = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(GLASS_FILL)
        setStroke(px(1f), GLASS_EDGE)
    }

    private fun applyInsets(insets: WindowInsets) {
        val b = Compat.bars(insets)
        val barTop = b[1]
        topInset = barTop.toFloat()
        bottomOffset = max(b[3].toFloat() + 6 * d, Compat.imeBottom(insets) + 10 * d)
        (title.layoutParams as LayoutParams).let {
            val want = barTop + px(46f)
            if (it.topMargin != want) {
                it.topMargin = want
                title.layoutParams = it
                (gearBtn.layoutParams as LayoutParams).topMargin = want
                gearBtn.layoutParams = gearBtn.layoutParams
                (closeBtn.layoutParams as LayoutParams).topMargin = barTop + px(22f)
                closeBtn.layoutParams = closeBtn.layoutParams
            }
        }
        updateBasketInsets()
        updateTransforms()
    }

    private fun updateBasketInsets() {
        val top = if (searchActive) topInset + 80 * d else topInset + 100 * d
        val bottomBar = if (searchActive) fieldH else islandH
        basket.setInsets(top, bottomOffset + bottomBar + 16 * d)
    }

    fun setProgress(p: Float) {
        // zamknięta szuflada wraca do „wszystkich” – każde otwarcie pokazuje wszystkie aplikacje
        if (p <= 0f && colorFilter != ColorGroup.ALL && !searchActive) {
            colorFilter = ColorGroup.ALL
            moveHighlight(dots.indexOfFirst { it.group == ColorGroup.ALL }.coerceAtLeast(0), false)
            applyFilter()
        }
        progress = p
        visibility = if (p > 0f) View.VISIBLE else View.GONE
        backdrop.alpha = (p * 255).toInt()
        updateTransforms()
    }

    private fun updateTransforms() {
        val p = progress
        basket.alpha = p
        basket.translationY = (1f - p) * 90 * d
        val head = p * p
        title.alpha = if (searchActive) 0f else head
        title.translationY = (1f - p) * 40 * d
        gearBtn.alpha = title.alpha
        gearBtn.translationY = title.translationY
        island.alpha = if (searchActive) island.alpha else p
        island.translationY = -bottomOffset + (1f - p) * 80 * d
        searchBox.translationY = -bottomOffset + (1f - p) * 80 * d
    }

    // ---------------------------------------------------------------- kolory

    private fun moveHighlight(slot: Int, animate: Boolean) {
        selectedSlot = slot
        val x = pillPad + slot * slotW + (slotW - 42 * d) / 2f
        if (animate) {
            highlight.animate().translationX(x).setDuration(260).setInterpolator(OvershootInterpolator(1.1f)).start()
            highlight.scaleX = 0.82f
            highlight.scaleY = 0.82f
            highlight.animate().scaleX(1f).scaleY(1f)
        } else {
            highlight.translationX = x
        }
    }

    fun selectColor(g: Int, slot: Int = dots.indexOfFirst { it.group == g }.coerceAtLeast(0)) {
        colorFilter = g
        moveHighlight(slot, true)
        applyFilter()
    }

    private fun applyFilter() {
        val q = query
        val c = colorFilter
        val anim = host.colorAnimations
        when {
            searchActive && q.isNotEmpty() -> basket.setFilter(true) { normText(it.label).contains(q) }
            searchActive -> {
                val keys = host.suggestionKeys().toHashSet()
                if (keys.isEmpty()) basket.setFilter(true) { true } else basket.setFilter(true) { it.key in keys }
            }
            else -> basket.setFilter(anim) { it.inColor(c) }
        }
    }

    // ---------------------------------------------------------------- wyszukiwanie

    fun openSearch() {
        if (searchActive) return
        searchActive = true
        val ease = PathInterpolator(0.25f, 0.9f, 0.3f, 1f)
        island.animate().alpha(0f).scaleX(0.85f).scaleY(0.85f).setDuration(160)
            .withEndAction { if (searchActive) island.visibility = View.INVISIBLE }.start()
        title.animate().alpha(0f).setDuration(150).start()
        gearBtn.animate().alpha(0f).setDuration(150).withEndAction { if (searchActive) gearBtn.visibility = View.INVISIBLE }.start()
        searchBox.visibility = View.VISIBLE
        searchBox.alpha = 0f
        searchBox.scaleX = 0.9f
        searchBox.animate().alpha(1f).scaleX(1f).setDuration(220).setInterpolator(ease).start()
        closeBtn.visibility = View.VISIBLE
        closeBtn.alpha = 0f
        closeBtn.scaleX = 0.6f; closeBtn.scaleY = 0.6f
        closeBtn.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(ease).start()
        search.requestFocus()
        Compat.showIme(search)
        updateBasketInsets()
        applyFilter()
    }

    fun closeSearch(animate: Boolean = true) {
        if (!searchActive) return
        searchActive = false
        Compat.hideIme(search)
        search.clearFocus()
        search.setText("")
        query = ""
        island.visibility = View.VISIBLE
        gearBtn.visibility = View.VISIBLE
        val dur = if (animate) 200L else 0L
        island.animate().alpha(progress).scaleX(1f).scaleY(1f).setDuration(dur).start()
        title.animate().alpha(progress * progress).setDuration(dur).start()
        gearBtn.animate().alpha(progress * progress).setDuration(dur).start()
        searchBox.animate().alpha(0f).scaleX(0.9f).setDuration(if (animate) 150L else 0L)
            .withEndAction { if (!searchActive) searchBox.visibility = View.INVISIBLE }.start()
        closeBtn.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(if (animate) 150L else 0L)
            .withEndAction { if (!searchActive) closeBtn.visibility = View.INVISIBLE }.start()
        updateBasketInsets()
        applyFilter()
    }

    @Suppress("unused")
    private fun clamp01(v: Float) = min(1f, max(0f, v))

    companion object {
        val GROUP_NAMES_EN = arrayOf("All", "Red", "Yellow", "Green", "Blue", "Purple", "Gray")
        val GROUP_NAMES = arrayOf("Wszystkie", "Czerwone", "Żółte", "Zielone", "Niebieskie", "Fioletowe", "Szare")
    }
}
