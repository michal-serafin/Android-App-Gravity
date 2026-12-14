package pl.gravity.launcher

import android.app.Activity
import android.app.Dialog
import android.appwidget.AppWidgetProviderInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Katalog widżetów jak w Androidzie: aplikacje z ikoną i nazwą, pod nimi przewijane karty
 * z prawdziwym podglądem (previewLayout z Androida 12+, inaczej obrazek podglądu albo ikona), nazwą i rozmiarem.
 */
class WidgetPicker(
    private val act: Activity,
    private val rows: List<Row>,
    private val onPick: (AppWidgetProviderInfo) -> Unit,
) {
    class Row(val info: AppWidgetProviderInfo, val app: String, val label: String, val span: Pair<Int, Int>)

    private val d = act.resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).roundToInt()
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var dialog: Dialog
    private lateinit var list: LinearLayout
    private val groups = ArrayList<Pair<String, View>>()

    fun show() {
        dialog = Dialog(act, android.R.style.Theme_DeviceDefault_NoActionBar)
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF2101014.toInt())
        }
        val title = TextView(act).apply {
            text = act.tr("Widgets", "Widżety")
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(22f), dp(14f), dp(22f), dp(8f))
        }
        val search = EditText(act).apply {
            hint = act.tr("Search widgets", "Szukaj widżetów")
            setHintTextColor(0x88FFFFFF.toInt())
            setTextColor(Color.WHITE)
            textSize = 16f
            isSingleLine = true
            background = GradientDrawable().apply { cornerRadius = dp(22f).toFloat(); setColor(0x26FFFFFF) }
            setPadding(dp(18f), dp(10f), dp(18f), dp(10f))
        }
        val scroll = ScrollView(act)
        list = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6f), 0, dp(24f))
        }
        scroll.addView(list)
        root.addView(title)
        root.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(18f); rightMargin = dp(18f); bottomMargin = dp(6f)
        })
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.setOnApplyWindowInsetsListener { v, insets ->
            val b = Compat.bars(insets)
            v.setPadding(b[0], b[1], b[2], b[3])
            insets
        }

        val byApp = rows.groupBy { it.info.provider.packageName }.values
            .sortedBy { it.first().app.lowercase() }
        for (g in byApp) {
            val v = group(g)
            groups += (g.first().app + " " + g.joinToString(" ") { it.label }).lowercase() to v
            list.addView(v)
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim()?.lowercase().orEmpty()
                for ((key, v) in groups) v.visibility = if (q.isEmpty() || key.contains(q)) View.VISIBLE else View.GONE
            }
        })

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            if (Build.VERSION.SDK_INT >= 30) setDecorFitsSystemWindows(false)
            statusBarColor = Color.TRANSPARENT
            navigationBarColor = Color.TRANSPARENT
        }
        dialog.setOnDismissListener { io.shutdownNow() }
        dialog.show()
    }

    private fun group(items: List<Row>): View {
        val first = items.first()
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10f), 0, dp(6f))
        }
        val head = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22f), 0, dp(22f), dp(8f))
        }
        val icon = ImageView(act)
        head.addView(icon, LinearLayout.LayoutParams(dp(30f), dp(30f)))
        head.addView(TextView(act).apply {
            text = if (items.size > 1) "${first.app}  ·  ${items.size}" else first.app
            textSize = 16f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(12f), 0, 0, 0)
        })
        box.addView(head)
        val hs = HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false }
        val strip = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16f), 0, dp(16f), 0)
        }
        for (r in items.sortedBy { it.label.lowercase() }) strip.addView(card(r))
        hs.addView(strip)
        box.addView(hs)
        load({ runCatching { act.packageManager.getApplicationIcon(first.info.provider.packageName) }.getOrNull() }) { icon.setImageDrawable(it) }
        return box
    }

    private fun card(r: Row): View {
        val (sx, sy) = r.span
        val ph = dp(124f)
        val pw = (ph * sx.toFloat() / sy.toFloat()).roundToInt().coerceIn(dp(96f), dp(250f))
        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
            isClickable = true
            background = GradientDrawable().apply { cornerRadius = dp(20f).toFloat(); setColor(0x1AFFFFFF) }
            setOnClickListener {
                dialog.dismiss()
                onPick(r.info)
            }
        }
        val frame = FrameLayout(act).apply {
            background = GradientDrawable().apply { cornerRadius = dp(16f).toFloat(); setColor(0x14FFFFFF) }
            clipToOutline = true
        }
        card.addView(frame, LinearLayout.LayoutParams(pw, ph))
        card.addView(TextView(act).apply {
            text = r.label
            textSize = 13f
            setTextColor(Color.WHITE)
            maxLines = 2
            setPadding(dp(4f), dp(6f), dp(4f), 0)
        }, LinearLayout.LayoutParams(pw, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(TextView(act).apply {
            text = "$sx × $sy"
            textSize = 12f
            setTextColor(0x99FFFFFF.toInt())
            setPadding(dp(4f), dp(2f), dp(4f), dp(2f))
        })
        fillPreview(r, frame, pw, ph)
        return card.also {
            it.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(10f)
            }
        }
    }

    /** podgląd: na żywo z previewLayout (Android 12+), inaczej obrazek podglądu, a w ostateczności ikona */
    private fun fillPreview(r: Row, frame: FrameLayout, pw: Int, ph: Int) {
        val info = r.info
        if (Build.VERSION.SDK_INT >= 31 && info.previewLayout != 0) {
            main.post {
                val v = runCatching {
                    RemoteViews(info.provider.packageName, info.previewLayout).apply(act, frame)
                }.getOrNull()
                if (v != null) {
                    // podgląd w naturalnym rozmiarze widżetu, zmniejszony do karty
                    val (cw, ch) = naturalSize(r)
                    frame.addView(v, FrameLayout.LayoutParams(cw, ch))
                    val k = minOf(pw.toFloat() / cw, ph.toFloat() / ch, 1f)
                    v.pivotX = 0f; v.pivotY = 0f
                    v.scaleX = k; v.scaleY = k
                    v.translationX = (pw - cw * k) / 2f
                    v.translationY = (ph - ch * k) / 2f
                } else imagePreview(info, frame)
            }
        } else imagePreview(info, frame)
    }

    private fun naturalSize(r: Row): Pair<Int, Int> {
        val w = maxOf(r.info.minWidth, dp(70f) * r.span.first)
        val h = maxOf(r.info.minHeight, dp(70f) * r.span.second)
        return w to h
    }

    private fun imagePreview(info: AppWidgetProviderInfo, frame: FrameLayout) {
        val iv = ImageView(act).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
        }
        frame.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val dpi = act.resources.displayMetrics.densityDpi
        load({
            runCatching { info.loadPreviewImage(act, dpi) }.getOrNull()
                ?: runCatching { info.loadIcon(act, dpi) }.getOrNull()
        }) { iv.setImageDrawable(it) }
    }

    private fun load(work: () -> Drawable?, done: (Drawable?) -> Unit) {
        runCatching {
            io.execute {
                val dr = runCatching(work).getOrNull()
                main.post { if (dialog.isShowing) done(dr) }
            }
        }
    }
}
