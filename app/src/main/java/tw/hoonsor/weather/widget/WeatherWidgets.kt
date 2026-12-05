package tw.hoonsor.weather.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.Visibility
import androidx.glance.visibility
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import tw.hoonsor.weather.Graph
import tw.hoonsor.weather.R
import tw.hoonsor.weather.domain.Aqi
import tw.hoonsor.weather.domain.ClothingItem
import tw.hoonsor.weather.domain.Uv
import tw.hoonsor.weather.domain.PlaceKind
import tw.hoonsor.weather.domain.WeatherIcon
import tw.hoonsor.weather.ui.MainActivity
import tw.hoonsor.weather.ui.theme.Palette

/** 推送與共用：所有小工具的內容都由這裡算好寫入（DESIGN.md 第 1、5、6 節） */
object WeatherWidgets {
    val KEY_DATA = stringPreferencesKey("data")
    val KEY_MODE = stringPreferencesKey("mode")
    /** 4×1 各自記住的地點參照（見 SavedPlace）：沒設定＝"auto" */
    val KEY_PLACE = stringPreferencesKey("place")

    /**
     * 算某個地點參照的小工具資料。"auto"：現在用目前位置、明天自動選家／學校（原本的行為）；
     * 其他：現在和明天都用那個地點（倬 2026-11-27：切換地點後兩頁都跟著換）。
     * [cacheOnly]：點地名切換時先用快取立刻畫，不等網路。
     */
    suspend fun dataFor(ref: String, typhoon: Boolean, cacheOnly: Boolean = false): String {
        val repo = Graph.repo
        val shift = repo.settings.shift
        if (ref == "auto") {
            val now = repo.cached(PlaceKind.CURRENT) ?: repo.cached(PlaceKind.HOME)
            val kind = runCatching { repo.autoKind() }.getOrDefault(PlaceKind.CURRENT)
            val tom = repo.cached(kind) ?: if (cacheOnly) null else runCatching { repo.snapshot(kind, maxAgeMin = 60) }.getOrNull()
            return WidgetData.build(now, kind, tom, typhoon, shift).toJson()
        }
        val snap = repo.cachedRef(ref) ?: if (cacheOnly) null else runCatching { repo.snapshotRef(ref, maxAgeMin = 60) }.getOrNull()
        val label = repo.refLabel(ref)
        if (snap == null) return WidgetData.EMPTY.copy(town = label ?: "載入中", updated = "更新中…").toJson()
        return WidgetData.build(snap, PlaceKind.of(ref) ?: PlaceKind.CURRENT, snap, typhoon, shift, placeLabel = label).toJson()
    }

    /** 這個 4×1 目前的地點；被刪掉的地點退回 auto */
    suspend fun placeOf(context: Context, id: GlanceId): String {
        val ref = getAppWidgetState(context, PreferencesGlanceStateDefinition, id)[KEY_PLACE] ?: "auto"
        return if (ref in Graph.repo.refs()) ref else "auto"
    }

    /** 所有 4×1 正在顯示的地點（背景更新只多抓這些自訂地點，省流量） */
    suspend fun refsInUse(context: Context): Set<String> =
        GlanceAppWidgetManager(context).getGlanceIds(Weather41::class.java).map { placeOf(context, it) }.toSet()

    suspend fun pushAll(context: Context) {
        Graph.init(context)
        val started = System.currentTimeMillis()
        var count = 0
        val repo = Graph.repo
        val ty = runCatching { repo.typhoons(maxAgeMin = 60).list.isNotEmpty() }.getOrDefault(false)
        val memo = HashMap<String, String>()
        val m = GlanceAppWidgetManager(context)
        for (id in m.getGlanceIds(Weather41::class.java)) {
            val ref = placeOf(context, id)
            val j = memo[ref] ?: dataFor(ref, ty).also { memo[ref] = it }
            updateAppWidgetState(context, id) { it[KEY_DATA] = j }
            Weather41().update(context, id)
            count++
        }
        // 2×2 沒有切換地點，維持 auto
        val auto = memo["auto"] ?: dataFor("auto", ty)
        listOf(WeatherNow22() to WeatherNow22::class.java, WeatherTomorrow22() to WeatherTomorrow22::class.java)
            .forEach { (w, cls) ->
                m.getGlanceIds(cls).forEach { id ->
                    updateAppWidgetState(context, id) { it[KEY_DATA] = auto }
                    w.update(context, id)
                    count++
                }
            }
        tw.hoonsor.log.HLog.i("Widget", "更新小工具 $count 個（${System.currentTimeMillis() - started} ms）")
    }

    fun icon(i: WeatherIcon) = when (i) {
        WeatherIcon.SUN -> R.drawable.ic_w_sun
        WeatherIcon.PARTLY -> R.drawable.ic_w_partly
        WeatherIcon.CLOUD -> R.drawable.ic_w_cloud
        WeatherIcon.RAIN -> R.drawable.ic_w_rain
        WeatherIcon.THUNDER -> R.drawable.ic_w_thunder
        WeatherIcon.FOG -> R.drawable.ic_w_fog
        WeatherIcon.SNOW -> R.drawable.ic_w_snow
        WeatherIcon.MOON -> R.drawable.ic_w_moon
        WeatherIcon.PARTLY_NIGHT -> R.drawable.ic_w_partly_night
    }

    fun cloth(c: ClothingItem) = when (c) {
        ClothingItem.TEE -> R.drawable.ic_c_tee
        ClothingItem.LONG_SLEEVE -> R.drawable.ic_c_long
        ClothingItem.LIGHT_JACKET, ClothingItem.JACKET -> R.drawable.ic_c_jacket
        ClothingItem.HEAVY_COAT -> R.drawable.ic_c_coat
        ClothingItem.UMBRELLA, ClothingItem.FOLDING_UMBRELLA -> R.drawable.ic_c_umbrella
        ClothingItem.SUNSCREEN -> R.drawable.ic_c_uv
        ClothingItem.WINDBREAKER -> R.drawable.ic_c_wind
        ClothingItem.MASK -> R.drawable.ic_c_mask
    }

    fun open(context: Context, section: String? = null) = actionStartActivity(
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .apply { if (section != null) putExtra(MainActivity.EXTRA_SECTION, section) }.setAction("open.$section"),
    )
}

private val ink = ColorProvider(Color.White)
private val soft = ColorProvider(Palette.inkSoft)
private val mute = ColorProvider(Palette.mute)
private val amber = ColorProvider(Palette.amberSoft)
private val rainC = ColorProvider(Palette.rain)
private val typhoonC = ColorProvider(Palette.typhoon)

@Composable
private fun T(s: String, size: TextUnit, color: ColorProvider = ink, bold: Boolean = false, modifier: GlanceModifier = GlanceModifier) =
    Text(s, modifier, style = TextStyle(color = color, fontSize = size, fontWeight = if (bold) FontWeight.Medium else FontWeight.Normal), maxLines = 1)

@Composable
private fun Img(res: Int, size: Int) = Image(ImageProvider(res), null, GlanceModifier.size(size.dp))

@Composable
private fun Badge(text: String) {
    Row(GlanceModifier.background(ImageProvider(R.drawable.bg_badge)).padding(horizontal = 5.dp, vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
        Image(ImageProvider(R.drawable.ic_w_storm), null, GlanceModifier.size(11.dp))
        T(text, 10.sp, typhoonC)
    }
}

private fun deg(v: Int?) = v?.let { "$it°" } ?: "--"

// ---------------- 4×1 ----------------

class Weather41 : GlanceAppWidget() {
    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition
    /** 用實際大小排版：桌面格子矮時切到精簡排法 */
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        Graph.init(context)
        val defMode = Graph.settings.widgetDefault
        provideContent {
            val prefs = currentState<Preferences>()
            val d = prefs[WeatherWidgets.KEY_DATA]?.let(WidgetData::fromJson) ?: WidgetData.EMPTY
            val mode = prefs[WeatherWidgets.KEY_MODE] ?: defMode
            if (mode == "C") ModeC(context, d) else ModeA(context, d)
        }
    }

    @Composable
    private fun Switch(mode: String) {
        Box(
            GlanceModifier.width(26.dp).height(64.dp).background(ImageProvider(R.drawable.bg_switch)).clickable(actionRunCallback<ToggleMode>()),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Image(ImageProvider(if (mode == "A") R.drawable.ic_dot_on else R.drawable.ic_dot_off), null, GlanceModifier.width(6.dp).height(if (mode == "A") 16.dp else 6.dp))
                Spacer(GlanceModifier.height(6.dp))
                Image(ImageProvider(if (mode == "C") R.drawable.ic_dot_on else R.drawable.ic_dot_off), null, GlanceModifier.width(6.dp).height(if (mode == "C") 16.dp else 6.dp))
            }
        }
    }

    /**
     * 版面 A：左「現在」（地點、溫度、今天高低溫）；旁邊一欄由上而下：天氣圖示、外出穿著圖示、水滴降雨機率；
     * 中間未來 4 天（高溫、低溫各一行，倬要求維持原樣）；右側切換鈕。格子矮（< 100dp）時字與圖示縮小。
     */
    @Composable
    private fun ModeA(context: Context, d: WidgetData) {
        val compact = LocalSize.current.height < 100.dp
        val vPad = if (compact) 3.dp else 6.dp
        Row(
            GlanceModifier.fillMaxSize().background(ImageProvider(R.drawable.bg_scrim)).padding(start = 10.dp, end = 4.dp, top = vPad, bottom = vPad),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 倬 2026-12-05（v0.11.2）：地名不能撐寬左欄（「臺北市」比「21°」寬時，穿著和天氣圖示會被推離溫度）。
            // 做法：兩層疊起來。底層的地名位置放一個隱形的「家」只佔高度；上層才放真正的地名（同樣高度結構、溫度那塊隱形），
            // 所以溫度和右邊圖示的間距固定是 8dp，不受地名長短影響。
            val nameSize = if (compact) 12.sp else 13.sp
            val tempBlock: @Composable (GlanceModifier) -> Unit = { m ->
                Column(m) {
                    T(deg(d.temp), if (compact) 30.sp else 36.sp)
                    T(if (d.stale) d.updated else "${deg(d.hi)} / ${deg(d.lo)}", if (compact) 11.sp else 12.sp, if (d.stale) mute else soft)
                }
            }
            Box(GlanceModifier.fillMaxHeight()) {
            Row(GlanceModifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
            Column(GlanceModifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                Row(GlanceModifier.padding(top = 3.dp, bottom = 3.dp).visibility(Visibility.Invisible)) { T("家", nameSize) }
                tempBlock(GlanceModifier.clickable(WeatherWidgets.open(context)))
            }
            // 倬 2026-11-27：溫度右邊的空位補滿：上面天氣圖示＋水滴降雨機率，下面外出穿著圖示
            // 倬 2026-11-27：這一欄緊貼溫度（寬度跟內容一樣、間距 8dp），把空間留給右邊 4 天
            Spacer(GlanceModifier.width(8.dp))
            Column(
                GlanceModifier.fillMaxHeight().clickable(WeatherWidgets.open(context, "tomorrow")),
                verticalAlignment = Alignment.CenterVertically, horizontalAlignment = Alignment.Start,
            ) {
                // 倬 2026-11-27（v0.10.2）：三列直排：天氣圖示／穿著／水滴降雨機率，整欄置中所以前兩列往上移
                // 倬 2026-12-05（v0.10.3）：天氣圖示在穿著那列上方置中；有空品警戒或颱風時天氣圖示縮小，右邊加一個警示圖示
                //（空品用 AQI 等級顏色，不寫文字）。降雨機率那列維持靠左。
                val alert = d.alertAqi != null || d.typhoon
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Img(WeatherWidgets.icon(d.icon), if (alert) (if (compact) 28 else 30) else (if (compact) 34 else 38))
                    if (d.typhoon) { Spacer(GlanceModifier.width(3.dp)); Img(R.drawable.ic_w_storm, if (compact) 20 else 22) }
                    else d.alertAqi?.let { aqi ->
                        Spacer(GlanceModifier.width(3.dp))
                        Image(ImageProvider(R.drawable.ic_haze), "空品${Aqi.level(aqi).color}", GlanceModifier.size((if (compact) 20 else 22).dp),
                            colorFilter = ColorFilter.tint(ColorProvider(Palette.aqi(Aqi.level(aqi)))))
                    }
                }
                if (d.wearItems.isNotEmpty()) {
                    Spacer(GlanceModifier.height(if (compact) 1.dp else 3.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        d.wearItems.take(3).forEachIndexed { i, it ->
                            if (i > 0) Spacer(GlanceModifier.width(3.dp))
                            // 三件（例如加了口罩）時縮小一點，避免擠到右邊 4 天
                            Img(WeatherWidgets.cloth(it), if (d.wearItems.size >= 3) (if (compact) 20 else 22) else (if (compact) 24 else 26))
                        }
                        // 只有一件時空間夠，加上文字（倬看不懂外套圖示）
                        if (d.wearItems.size == 1) T(" " + d.wearItems[0].label, 12.sp, soft)
                    }
                }
                }
                Spacer(GlanceModifier.height(if (compact) 1.dp else 3.dp))
                RainPct(d.rainNow, if (compact) 12.sp else 13.sp, if (compact) 12 else 14)
            }
            }
            // 上層：真正的地名。點地名切到下一個地點（倬 2026-11-27：自動 → 家 → 學校 → 自訂地點，兩頁都跟著換）。
            // 可點範圍往右多 10dp、上下 3dp；下面隱形的溫度只用來對齊高度，隱形的東西不會攔截點擊。
            // 倬 2026-12-05：A 版不在地名旁放「空品橘／颱風」文字標籤，改成天氣圖示右邊的小圖示
            Column(GlanceModifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                Row(GlanceModifier.clickable(actionRunCallback<CyclePlace>()).padding(top = 3.dp, bottom = 3.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    // 超過 4 個字截成 3 字＋「…」，避免蓋到右邊的天氣圖示
                    T(if (d.town.length > 4) d.town.take(3) + "…" else d.town, nameSize)
                    Spacer(GlanceModifier.width(2.dp))
                    Img(R.drawable.ic_swap, if (compact) 11 else 12)
                }
                tempBlock(GlanceModifier.visibility(Visibility.Invisible))
            }
            }
            Row(GlanceModifier.defaultWeight().fillMaxHeight().clickable(WeatherWidgets.open(context, "week")), verticalAlignment = Alignment.CenterVertically) {
                d.days.forEach { day ->
                    Column(GlanceModifier.defaultWeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                        // 倬 2026-11-27：4 天維持原本樣式（高溫、低溫各一行）；格子矮時只把圖示縮小，不併行
                        // 倬 2026-12-05（v0.10.4）：圖示放大（30／36dp），把各天之間的空白吃掉
                        T(day.name, 12.sp, soft)
                        Img(WeatherWidgets.icon(day.icon), if (compact) 30 else 36)
                        T("${day.hi}°", 12.sp)
                        T("${day.lo}°", 12.sp, mute)
                    }
                }
            }
            Switch("A")
        }
    }

    /**
     * 版面 C：三等分（倬 2026-11-27 要求）：明天天氣｜明天紫外線｜明天空品（AQI 預報＋附近測站現在的 PM2.5）。
     * 環境部只有「空品區 AQI 預報」，沒有 PM2.5 濃度預報，所以 PM2.5 顯示的是現在值。
     */
    @Composable
    private fun ModeC(context: Context, d: WidgetData) {
        val compact = LocalSize.current.height < 100.dp
        val big = if (compact) 18.sp else 22.sp
        Row(
            GlanceModifier.fillMaxSize().background(ImageProvider(R.drawable.bg_panel_c)).padding(start = 7.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 明天天氣
            Column(GlanceModifier.defaultWeight().fillMaxHeight().background(ImageProvider(R.drawable.bg_block_tomorrow)).padding(horizontal = 7.dp, vertical = 4.dp).clickable(WeatherWidgets.open(context, "tomorrow"))) {
                // 倬 2026-11-27：氣溫放大、獨佔中間一整行；天氣圖示移到標題列右側，降雨機率在區塊底部置中（v0.10.1 倬要求）
                Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(GlanceModifier.defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
                        if (d.badge != null) { T("明天", 11.sp, amber); Spacer(GlanceModifier.width(3.dp)); Badge(d.badge) } else T(d.tomorrowLabel, 11.sp, amber)
                    }
                    Img(WeatherWidgets.icon(d.tomorrowIcon), if (compact) 20 else 24)
                }
                Row(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
                    T(if (d.tomorrowLo != null) "${d.tomorrowLo}–${d.tomorrowHi}°" else "--", if (compact) 21.sp else 25.sp)
                }
                Row(GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    RainPct(listOfNotNull(d.tomorrowRainDay, d.tomorrowRainNight).maxOrNull(), 11.sp)
                }
            }
            Spacer(GlanceModifier.width(5.dp))
            // 明天紫外線
            val uvLevel = d.tomorrowUv?.let(Uv::level)
            val uvC = uvLevel?.let { ColorProvider(Palette.uv(it)) } ?: mute
            Column(GlanceModifier.defaultWeight().fillMaxHeight().background(ImageProvider(R.drawable.bg_block)).padding(horizontal = 7.dp, vertical = 4.dp).clickable(WeatherWidgets.open(context, "tomorrow"))) {
                Row(verticalAlignment = Alignment.CenterVertically) { Img(R.drawable.ic_c_uv, 12); T(" 紫外線", 11.sp, soft) }
                Row(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
                    T(d.tomorrowUv?.toString() ?: "--", big, uvC)
                    Spacer(GlanceModifier.width(4.dp))
                    T(uvLevel?.label ?: "", 11.sp, uvC)
                }
                T(if (d.tomorrowUv == null) "沒有資料" else if (d.tomorrowUv >= 6) "中午要防曬" else "不用特別防曬", 11.sp, soft)
            }
            Spacer(GlanceModifier.width(5.dp))
            // 明天空品
            val aqiLevel = d.tomorrowAqi?.let(Aqi::level)
            val aqiC = aqiLevel?.let { ColorProvider(Palette.aqi(it)) } ?: mute
            Column(GlanceModifier.defaultWeight().fillMaxHeight().background(ImageProvider(R.drawable.bg_block)).padding(horizontal = 7.dp, vertical = 4.dp).clickable(WeatherWidgets.open(context))) {
                Row(verticalAlignment = Alignment.CenterVertically) { Img(R.drawable.ic_haze, 12); T(" 空品", 11.sp, soft) }
                Row(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
                    T(d.tomorrowAqi?.toString() ?: "--", big, aqiC)
                    Spacer(GlanceModifier.width(4.dp))
                    T(aqiLevel?.let(::aqiShort) ?: "", 11.sp, aqiC)
                }
                T(d.pm25Now?.let { "PM2.5 $it" } ?: "沒有空品資料", 11.sp, soft)
            }
            Switch("C")
        }
    }
}

/** 小工具空間小，AQI 等級用兩個字：良好、普通，橘色以上直接講顏色 */
private fun aqiShort(l: Aqi.Level) = when (l) {
    Aqi.Level.GREEN -> "良好"; Aqi.Level.YELLOW -> "普通"; Aqi.Level.ORANGE -> "橘色"
    Aqi.Level.RED -> "紅色"; Aqi.Level.PURPLE -> "紫色"; Aqi.Level.MAROON -> "褐紅"
}

/** 水滴＋降雨機率（沒有資料就不顯示） */
@Composable
private fun RainPct(p: Int?, size: TextUnit, drop: Int = 10) {
    if (p == null) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Img(R.drawable.ic_drop, drop)
        T(" $p%", size, rainC)
    }
}

/** 點右側圓點：切換這一個小工具的版面（每個小工具各自記住） */
class ToggleMode : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Graph.init(context)
        val def = Graph.settings.widgetDefault
        updateAppWidgetState(context, glanceId) { p -> p[WeatherWidgets.KEY_MODE] = if ((p[WeatherWidgets.KEY_MODE] ?: def) == "A") "C" else "A" }
        Weather41().update(context, glanceId)
    }
}

/**
 * 點 4×1 的地名：切到下一個地點，只用快取立刻畫完就結束；定位與抓新資料丟到背景。
 * 倬 2026-12-05（v0.11.3）：小工具的點擊是一次處理一個，原本這裡等定位＋抓網路（自動模式約 6 秒）才結束，
 * 期間連點全部排隊、最後一口氣連跳。現在點擊本身只讀快取；颱風也只看快取。
 */
class CyclePlace : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Graph.init(context)
        val repo = Graph.repo
        val next = repo.nextRef(WeatherWidgets.placeOf(context, glanceId))
        val t0 = System.currentTimeMillis()
        // maxAgeMin 給到最大＝只要有快取就用，不在點擊當下上網
        val ty = runCatching { repo.typhoons(maxAgeMin = Long.MAX_VALUE).list.isNotEmpty() }.getOrDefault(false)
        val quick = WeatherWidgets.dataFor(next, ty, cacheOnly = true)
        updateAppWidgetState(context, glanceId) { it[WeatherWidgets.KEY_PLACE] = next; it[WeatherWidgets.KEY_DATA] = quick }
        Weather41().update(context, glanceId)
        tw.hoonsor.log.HLog.i("Widget", "小工具切換地點（$next，畫面 ${System.currentTimeMillis() - t0}ms）")
        refreshLater(context.applicationContext, glanceId, next, quick)
    }

    companion object {
        /** 每個小工具只留最後一次切換的背景更新；連點時前面的取消 */
        private val jobs = java.util.concurrent.ConcurrentHashMap<GlanceId, kotlinx.coroutines.Job>()

        /** 背景：等 0.8 秒確定沒再點，才定位／抓新資料；抓完若還停在同一個地點才更新畫面 */
        fun refreshLater(context: Context, glanceId: GlanceId, ref: String, quick: String) {
            jobs[glanceId]?.cancel()
            jobs[glanceId] = Graph.appScope.launch {
                kotlinx.coroutines.delay(800)
                val repo = Graph.repo
                runCatching { if (ref == "auto") repo.snapshot(PlaceKind.CURRENT, maxAgeMin = 30) else repo.snapshotRef(ref, maxAgeMin = 30) }
                    .onFailure { if (it !is kotlinx.coroutines.CancellationException) tw.hoonsor.log.HLog.w("Widget", "切換地點後抓天氣失敗", it) }
                val ty = runCatching { repo.typhoons(maxAgeMin = 120).list.isNotEmpty() }.getOrDefault(false)
                ensureActive()
                val fresh = WeatherWidgets.dataFor(ref, ty)
                if (fresh != quick && WeatherWidgets.placeOf(context, glanceId) == ref) {
                    updateAppWidgetState(context, glanceId) { it[WeatherWidgets.KEY_DATA] = fresh }
                    Weather41().update(context, glanceId)
                }
            }
        }
    }
}

// ---------------- 2×2 ----------------

class WeatherNow22 : GlanceAppWidget() {
    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val d = currentState<Preferences>()[WeatherWidgets.KEY_DATA]?.let(WidgetData::fromJson) ?: WidgetData.EMPTY
            Column(GlanceModifier.fillMaxSize().background(ImageProvider(R.drawable.bg_glass)).padding(12.dp).clickable(WeatherWidgets.open(context))) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(d.town, 12.sp, soft)
                    if (d.badge != null) { Spacer(GlanceModifier.width(4.dp)); Badge(d.badge) }
                }
                Row(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
                    T(deg(d.temp), 38.sp, modifier = GlanceModifier.defaultWeight())
                    Img(WeatherWidgets.icon(d.icon), 40)
                }
                T("${deg(d.hi)}/${deg(d.lo)}" + (d.rainNow?.let { " · 雨 $it%" } ?: ""), 12.sp, soft)
                Spacer(GlanceModifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    d.tomorrowItems.take(3).forEach { Img(WeatherWidgets.cloth(it), 17) }
                    T(" 明天" + d.tomorrowItems.take(2).joinToString("＋", prefix = " ") { it.label }, 11.sp, soft)
                }
            }
        }
    }
}

class WeatherTomorrow22 : GlanceAppWidget() {
    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val d = currentState<Preferences>()[WeatherWidgets.KEY_DATA]?.let(WidgetData::fromJson) ?: WidgetData.EMPTY
            Column(GlanceModifier.fillMaxSize().background(ImageProvider(R.drawable.bg_glass)).padding(12.dp).clickable(WeatherWidgets.open(context, "tomorrow"))) {
                T(d.tomorrowLabel, 12.sp, amber)
                Row(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
                    T(if (d.tomorrowLo != null) "${d.tomorrowLo}–${d.tomorrowHi}°" else "--", 28.sp, modifier = GlanceModifier.defaultWeight())
                    Img(WeatherWidgets.icon(d.tomorrowIcon), 34)
                }
                T("降雨 ${d.tomorrowRainDay?.let { "$it%" } ?: "--"} → ${d.tomorrowRainNight?.let { "$it%" } ?: "--"}", 12.sp, rainC)
                Spacer(GlanceModifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    d.tomorrowItems.take(3).forEach { Img(WeatherWidgets.cloth(it), 18) }
                    T(" " + d.tomorrowItems.take(3).joinToString("＋") { it.label }, 11.sp, soft)
                }
            }
        }
    }
}

class Weather41Receiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = Weather41()
    override fun onEnabled(context: Context) { super.onEnabled(context); tw.hoonsor.weather.work.Scheduler.refreshNow(context) }
}
class WeatherNow22Receiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = WeatherNow22()
    override fun onEnabled(context: Context) { super.onEnabled(context); tw.hoonsor.weather.work.Scheduler.refreshNow(context) }
}
class WeatherTomorrow22Receiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = WeatherTomorrow22()
    override fun onEnabled(context: Context) { super.onEnabled(context); tw.hoonsor.weather.work.Scheduler.refreshNow(context) }
}
