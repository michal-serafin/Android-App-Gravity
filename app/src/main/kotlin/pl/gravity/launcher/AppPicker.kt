package pl.gravity.launcher

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Katalog aplikacji do dodania na pulpit: siatka ikon z nazwami, wyszukiwarka,
 * stuknięcie zaznacza (kilka naraz), przycisk na dole dodaje zaznaczone.
 */
class AppPicker(
    private val act: Activity,
    private val apps: List<AppEntry>,
    private val onAdd: (List<AppEntry>) -> Unit,
) {
    private val d = act.resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).roundToInt()
    private val picked = LinkedHashSet<AppEntry>()
    private lateinit var dialog: Dialog
    private lateinit var addBtn: TextView
    private val cells = ArrayList<Pair<AppEntry, View>>()

    fun show() {
        dialog = Dialog(act, android.R.style.Theme_DeviceDefault_NoActionBar)
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF2101014.toInt())
        }
        root.addView(TextView(act).apply {
            text = act.tr("Add apps", "Dodaj aplikacje")
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(22f), dp(14f), dp(22f), dp(8f))
        })
        val search = EditText(act).apply {
            hint = act.tr("Search apps", "Szukaj aplikacji")
            setHintTextColor(0x88FFFFFF.toInt())
            setTextColor(Color.WHITE)
            textSize = 16f
            isSingleLine = true
            background = GradientDrawable().apply { cornerRadius = dp(22f).toFloat(); setColor(0x26FFFFFF) }
            setPadding(dp(18f), dp(10f), dp(18f), dp(10f))
        }
        root.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(18f); rightMargin = dp(18f); bottomMargin = dp(6f)
        })

        val cols = 4
        val screenW = act.resources.displayMetrics.widthPixels
        val cellW = (screenW - dp(24f)) / cols
        val grid = GridLayout(act).apply {
            columnCount = cols
            setPadding(dp(12f), dp(6f), dp(12f), dp(24f))
        }
        for (a in apps) {
            val v = cell(a, cellW)
            cells += a to v
            grid.addView(v, GridLayout.LayoutParams().apply { width = cellW; height = ViewGroup.LayoutParams.WRAP_CONTENT })
        }
        val scroll = ScrollView(act).apply { addView(grid) }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val bar = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18f), dp(10f), dp(18f), dp(12f))
        }
        bar.addView(TextView(act).apply {
            text = act.tr("Cancel", "Anuluj")
            textSize = 16f
            setTextColor(0xCCFFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(18f), dp(12f), dp(18f), dp(12f))
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addBtn = TextView(act).apply {
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(18f), dp(12f), dp(18f), dp(12f))
            setOnClickListener {
                if (picked.isEmpty()) return@setOnClickListener
                dialog.dismiss()
                onAdd(picked.toList())
            }
        }
        bar.addView(addBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f).apply { leftMargin = dp(10f) })
        root.addView(bar)
        refreshButton()

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim()?.lowercase().orEmpty()
                for ((a, v) in cells) v.visibility = if (q.isEmpty() || a.label.lowercase().contains(q)) View.VISIBLE else View.GONE
            }
        })
        root.setOnApplyWindowInsetsListener { v, insets ->
            val b = Compat.bars(insets)
            v.setPadding(b[0], b[1], b[2], b[3])
            insets
        }

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            if (Build.VERSION.SDK_INT >= 30) setDecorFitsSystemWindows(false)
            statusBarColor = Color.TRANSPARENT
            navigationBarColor = Color.TRANSPARENT
        }
        dialog.show()
    }

    private fun refreshButton() {
        val n = picked.size
        addBtn.text = if (n == 0) act.tr("Tap apps to pick", "Stuknij aplikacje") else act.tr("Add $n", "Dodaj $n")
        addBtn.setTextColor(if (n == 0) 0x88FFFFFF.toInt() else Color.BLACK)
        addBtn.background = GradientDrawable().apply {
            cornerRadius = dp(24f).toFloat()
            setColor(if (n == 0) 0x1FFFFFFF else Color.WHITE)
        }
    }

    private fun cell(a: AppEntry, cellW: Int): View {
        val iconPx = dp(54f)
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4f), dp(10f), dp(4f), dp(10f))
        }
        val frame = FrameLayout(act)
        val iv = ImageView(act)
        frame.addView(iv, FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER))
        val check = TextView(act).apply {
            text = "✓"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
            visibility = View.GONE
        }
        frame.addView(check, FrameLayout.LayoutParams(dp(22f), dp(22f), Gravity.TOP or Gravity.END))
        box.addView(frame, LinearLayout.LayoutParams(iconPx + dp(12f), iconPx + dp(6f)))
        box.addView(TextView(act).apply {
            text = if (a.isWork) "${a.label} (${act.tr("work", "praca")})" else a.label
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(6f), 0, 0)
        }, LinearLayout.LayoutParams(cellW - dp(8f), ViewGroup.LayoutParams.WRAP_CONTENT))
        box.setOnClickListener {
            if (!picked.remove(a)) picked += a
            val on = a in picked
            check.visibility = if (on) View.VISIBLE else View.GONE
            iv.alpha = if (on) 0.55f else 1f
            box.background = if (on) GradientDrawable().apply { cornerRadius = dp(18f).toFloat(); setColor(0x22FFFFFF) } else null
            Haptics.tick(act)
            refreshButton()
        }
        iv.setImageDrawable(a.icon.constantState?.newDrawable(act.resources) ?: a.icon)
        return box
    }
}
