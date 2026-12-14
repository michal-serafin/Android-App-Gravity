package pl.gravity.launcher

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

class HomeItem(
    val type: Int,
    var appKey: String = "",
    var widgetId: Int = -1,
    var x: Int = 0,
    var y: Int = 0,
    var spanX: Int = 1,
    var spanY: Int = 1,
    /**
     * widżet: dostawca jako „pakiet/klasa#numer profilu” – żeby odróżnić aplikację naprawdę odinstalowaną
     * od chwilowego braku (aktualizacja dostawcy, wstrzymany profil pracy); pusty = nieznany (starszy zapis)
     */
    var provider: String = "",
) {
    /** widżet systemowy albo wbudowany (zegar) – prostokąt na siatce */
    val isWidget get() = type != APP

    companion object {
        const val APP = 0
        const val WIDGET = 1
        /** wbudowany podwójny zegar; appKey = druga strefa czasowa (np. Europe/Moscow) */
        const val CLOCK = 2
    }
}

/** Układ pulpitu: strony z ikonami/widżetami na siatce + dok. Zapis w JSON. */
class HomeModel(private val prefs: Prefs) {
    val pages = ArrayList<ArrayList<HomeItem>>()
    val dock = ArrayList<String>()
    var isNew = true
        private set

    fun load() {
        pages.clear()
        dock.clear()
        val s = prefs.homeLayout
        if (s.isNotEmpty()) {
            try {
                val o = JSONObject(s)
                val pa = o.getJSONArray("pages")
                for (p in 0 until pa.length()) {
                    val list = ArrayList<HomeItem>()
                    val arr = pa.getJSONArray(p)
                    for (k in 0 until arr.length()) {
                        val it = arr.getJSONObject(k)
                        list += HomeItem(
                            type = it.optInt("t"),
                            appKey = it.optString("k"),
                            widgetId = it.optInt("id", -1),
                            x = it.optInt("x"), y = it.optInt("y"),
                            spanX = it.optInt("w", 1), spanY = it.optInt("h", 1),
                            provider = it.optString("p"),
                        )
                    }
                    pages += list
                }
                val da = o.optJSONArray("dock") ?: JSONArray()
                for (k in 0 until da.length()) dock += da.getString(k)
                isNew = false
            } catch (t: Throwable) {
                Log.w("GravityModel", "zły zapis układu", t)
            }
        }
        if (pages.isEmpty()) pages.add(ArrayList())
    }

    fun save() {
        val o = JSONObject()
        val pa = JSONArray()
        for (p in pages) {
            val arr = JSONArray()
            for (it in p) {
                arr.put(JSONObject().apply {
                    put("t", it.type); put("k", it.appKey); put("id", it.widgetId)
                    put("x", it.x); put("y", it.y); put("w", it.spanX); put("h", it.spanY)
                    if (it.provider.isNotEmpty()) put("p", it.provider)
                })
            }
            pa.put(arr)
        }
        o.put("pages", pa)
        o.put("dock", JSONArray(dock))
        prefs.homeLayout = o.toString()
        isNew = false
    }

    fun occupancy(page: Int, cols: Int, rows: Int, exclude: HomeItem? = null): Array<BooleanArray> {
        val g = Array(rows) { BooleanArray(cols) }
        for (it in pages.getOrNull(page) ?: return g) {
            if (it === exclude) continue
            for (yy in it.y until it.y + it.spanY) for (xx in it.x until it.x + it.spanX) {
                if (yy in 0 until rows && xx in 0 until cols) g[yy][xx] = true
            }
        }
        return g
    }

    fun isFree(page: Int, x: Int, y: Int, sx: Int, sy: Int, cols: Int, rows: Int, exclude: HomeItem? = null): Boolean {
        if (x < 0 || y < 0 || x + sx > cols || y + sy > rows) return false
        val g = occupancy(page, cols, rows, exclude)
        for (yy in y until y + sy) for (xx in x until x + sx) if (g[yy][xx]) return false
        return true
    }

    fun findFree(page: Int, sx: Int, sy: Int, cols: Int, rows: Int): IntArray? {
        val g = occupancy(page, cols, rows)
        for (y in 0..rows - sy) for (x in 0..cols - sx) {
            var ok = true
            loop@ for (yy in y until y + sy) for (xx in x until x + sx) if (g[yy][xx]) {
                ok = false
                break@loop
            }
            if (ok) return intArrayOf(x, y)
        }
        return null
    }

    fun itemAt(page: Int, cx: Int, cy: Int): HomeItem? =
        pages.getOrNull(page)?.firstOrNull { cx >= it.x && cx < it.x + it.spanX && cy >= it.y && cy < it.y + it.spanY }

    /** wstaw w pierwsze wolne miejsce zaczynając od [startPage]; dokłada strony gdy brak miejsca */
    fun addToFirstFree(item: HomeItem, cols: Int, rows: Int, startPage: Int): Int {
        var p = startPage.coerceIn(0, pages.size - 1)
        while (true) {
            if (p >= pages.size) pages.add(ArrayList())
            val pos = findFree(p, item.spanX, item.spanY, cols, rows)
            if (pos != null) {
                item.x = pos[0]
                item.y = pos[1]
                pages[p] += item
                return p
            }
            p++
            if (p > 60) return -1
        }
    }

    /** usuwa puste strony (zostaje co najmniej jedna); zwraca nowy indeks strony [keep] */
    fun removeEmptyPages(keep: Int): Int {
        var k = keep
        var i = pages.size - 1
        while (i >= 0 && pages.size > 1) {
            if (pages[i].isEmpty()) {
                pages.removeAt(i)
                if (i < k) k--
            }
            i--
        }
        return k.coerceIn(0, pages.size - 1)
    }

    /** dopasuj układ do siatki (np. gdy zmieniła się liczba wierszy) */
    fun fitToGrid(cols: Int, rows: Int) {
        val overflow = ArrayList<HomeItem>()
        for ((p, list) in pages.withIndex()) {
            val it = list.iterator()
            while (it.hasNext()) {
                val item = it.next()
                item.spanX = item.spanX.coerceIn(1, cols)
                item.spanY = item.spanY.coerceIn(1, rows)
                if (item.x + item.spanX > cols || item.y + item.spanY > rows) {
                    it.remove()
                    overflow += item
                }
            }
            if (p < 0) break
        }
        for (item in overflow) addToFirstFree(item, cols, rows, 0)
    }
}
