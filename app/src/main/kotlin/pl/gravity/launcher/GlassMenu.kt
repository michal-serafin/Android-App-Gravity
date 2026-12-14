package pl.gravity.launcher

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Menu w stylu matowego szkła (jak w HyperOS): półprzezroczysty, rozmyty panel z zaokrąglonymi rogami,
 * cienką jasną obwódką i nagłówkiem (ikona + nazwa). Ten sam łańcuch co AlertDialog.Builder
 * (setTitle / setIcon / setItems / show), żeby miejsca wywołania prawie się nie zmieniły.
 */
class GlassMenu(private val act: Activity) {
    private var title: CharSequence? = null
    private var icon: Drawable? = null
    private var items: Array<out CharSequence> = emptyArray()
    private var onPick: ((Any?, Int) -> Unit)? = null
    private val danger = HashSet<Int>()

    private val d = act.resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).roundToInt()

    fun setTitle(t: CharSequence?) = apply { title = t }
    fun setIcon(dr: Drawable?) = apply { icon = dr }
    fun setItems(list: Array<out CharSequence>, pick: (Any?, Int) -> Unit) = apply { items = list; onPick = pick }

    /** pozycje z akcją niszczącą (odinstaluj, usuń) – na czerwono */
    fun danger(vararg idx: Int) = apply { danger += idx.toList() }

    fun show(): Dialog {
        val dlg = Dialog(act, android.R.style.Theme_DeviceDefault_NoActionBar)
        val blur = Build.VERSION.SDK_INT >= 31 &&
            runCatching { act.windowManager.isCrossWindowBlurEnabled }.getOrDefault(false)

        val panel = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8f), dp(10f), dp(8f), dp(10f))
            // przy rozmyciu panel jest bardziej przejrzysty; bez niego (stare Androidy, wyłączone rozmycie) – gęstszy
            // szkło + lekka niebieska poświata od góry panelu (kształt i obrys bierze z pierwszej warstwy)
            background = android.graphics.drawable.LayerDrawable(arrayOf(
                GradientDrawable().apply {
                    cornerRadius = dp(28f).toFloat()
                    setColor(if (blur) 0x8C1C1C22.toInt() else 0xF0202026.toInt())
                    setStroke(dp(1f), 0x2EFFFFFF)
                },
                Glass.glow(dp(300f).toFloat(), 0f, 0x5A),
            ))
            clipToOutline = true
            elevation = dp(12f).toFloat()
        }

        if (title != null || icon != null) {
            val head = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14f), dp(6f), dp(14f), dp(12f))
            }
            icon?.let {
                head.addView(ImageView(act).apply { setImageDrawable(it) }, LinearLayout.LayoutParams(dp(40f), dp(40f)).apply { rightMargin = dp(12f) })
            }
            title?.let {
                head.addView(TextView(act).apply {
                    text = it
                    textSize = 17f
                    setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
                    setTextColor(Color.WHITE)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            panel.addView(head)
            panel.addView(View(act).apply { setBackgroundColor(0x1FFFFFFF) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f)).apply { leftMargin = dp(14f); rightMargin = dp(14f); bottomMargin = dp(6f) })
        }

        for ((i, label) in items.withIndex()) {
            val row = TextView(act).apply {
                text = label
                textSize = 16f
                setTextColor(if (i in danger) 0xFFFF6B6B.toInt() else 0xF2FFFFFF.toInt())
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(50f)
                setPadding(dp(16f), 0, dp(16f), 0)
                background = RippleDrawable(
                    ColorStateList.valueOf(0x33FFFFFF),
                    null,
                    GradientDrawable().apply { cornerRadius = dp(18f).toFloat(); setColor(Color.WHITE) },
                )
                setOnClickListener {
                    Haptics.tick(act)
                    dlg.dismiss()
                    onPick?.invoke(null, i)
                }
            }
            panel.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        val sw = act.resources.displayMetrics.widthPixels
        val root = FrameLayout(act).apply {
            // stuknięcie obok panelu zamyka menu
            setOnClickListener { dlg.dismiss() }
            addView(panel, FrameLayout.LayoutParams((sw * 0.78f).roundToInt().coerceAtMost(dp(360f)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        panel.isClickable = true   // stuknięcie w panel nie zamyka

        dlg.setContentView(root)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(if (blur) 0.25f else 0.45f)
            if (blur && Build.VERSION.SDK_INT >= 31) {
                // rozmyty cały ekran za menu – panel wygląda jak szkło nad pulpitem
                addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                attributes = attributes.apply { blurBehindRadius = dp(24f) }
            }
            setWindowAnimations(0)
        }
        dlg.setCanceledOnTouchOutside(true)

        // wejście: lekkie powiększenie i pojawienie się, jak w HyperOS
        panel.alpha = 0f
        panel.scaleX = 0.92f
        panel.scaleY = 0.92f
        dlg.setOnShowListener {
            panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(200)
                .setInterpolator(PathInterpolator(0.2f, 0.9f, 0.3f, 1f)).start()
        }
        dlg.show()
        return dlg
    }
}
