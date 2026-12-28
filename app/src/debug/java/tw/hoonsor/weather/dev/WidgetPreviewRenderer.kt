package tw.hoonsor.weather.dev

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.widget.RemoteViews
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.graphics.drawable.GradientDrawable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.compose
import tw.hoonsor.weather.domain.ClothingItem
import tw.hoonsor.weather.domain.WeatherIcon
import tw.hoonsor.weather.widget.Weather41
import tw.hoonsor.weather.widget.WeatherNow22
import tw.hoonsor.weather.widget.WeatherTomorrow22
import tw.hoonsor.weather.widget.WeatherWidgets
import tw.hoonsor.weather.widget.WidgetData

/**
 * 把桌面小工具用虛構資料畫成預覽圖（appwidget-provider 的 previewImage）。只在 debug 版。
 * 小工具外觀改了就重跑：用法見 AGENTS.md「小工具預覽圖」。固定繁中、字級 1、480dpi，每次產出一致。
 */
class WidgetPreviewRenderer : Instrumentation() {
    /** [w]、[h]：桌面上的預設大小（dp）；[night]：深色模式；[backdrop]：半透明小工具後面墊的虛擬桌布 */
    private class Shot(val name: String, val w: Int, val h: Int, val night: Boolean = true, val backdrop: Drawable? = null, val views: suspend (Context) -> RemoteViews)

    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        val out = Bundle()
        val act = startActivitySync(Intent(targetContext, WidgetPreviewActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as WidgetPreviewActivity
        shots().forEach { s ->
            val config = Configuration(act.resources.configuration).apply {
                setLocale(Locale.TAIWAN); fontScale = 1f; densityDpi = DPI
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or (if (s.night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
            }
            val ctx = ContextThemeWrapper(act.createConfigurationContext(config), android.R.style.Theme_DeviceDefault)
            val rv = runBlocking { s.views(ctx) }
            val px = { dp: Int -> dp * DPI / 160 }
            runOnMainSync { act.show(ctx, rv, px(s.w), px(s.h), s.backdrop) }
            Thread.sleep(1_000) // 等清單列與動畫畫完
            val latch = CountDownLatch(1)
            var bmp: Bitmap? = null
            runOnMainSync { act.capture { bmp = it; latch.countDown() } }
            latch.await(5, TimeUnit.SECONDS)
            val file = File(targetContext.getExternalFilesDir(null), s.name + ".png")
            val ok = bmp?.let { b -> file.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } } ?: false
            out.putString(s.name, if (ok) "${bmp!!.width}x${bmp!!.height}" else "失敗")
        }
        finish(Activity.RESULT_OK, out)
    }

    private val sample = WidgetData(
        town = "臺北市", temp = 23, icon = WeatherIcon.PARTLY, hi = 26, lo = 19, rainNow = 20,
        days = listOf(
            WidgetData.Day("週四", WeatherIcon.SUN, 27, 20), WidgetData.Day("週五", WeatherIcon.CLOUD, 25, 19),
            WidgetData.Day("週六", WeatherIcon.RAIN, 22, 17), WidgetData.Day("週日", WeatherIcon.PARTLY, 24, 18),
        ),
        tomorrowLabel = "明天", tomorrowLo = 20, tomorrowHi = 27, tomorrowIcon = WeatherIcon.SUN, tomorrowRainDay = 10, tomorrowRainNight = 30,
        tomorrowItems = listOf(ClothingItem.TEE, ClothingItem.LIGHT_JACKET), badge = null, updated = "08:00 更新", stale = false,
        tomorrowUv = 6, tomorrowAqi = 42, pm25Now = 11, wearItems = listOf(ClothingItem.LONG_SLEEVE, ClothingItem.LIGHT_JACKET),
    )

    /** 小工具是半透明的，單獨看白字會看不清楚，後面墊一塊像桌布的藍色漸層 */
    private fun sky() = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF34507A.toInt(), 0xFF5B7FA6.toInt())).apply { cornerRadius = 22 * DPI / 160f }

    private fun shot(name: String, w: Int, h: Int, widget: GlanceAppWidget) = Shot(name, w, h, backdrop = sky()) {
        widget.compose(it, size = DpSize(w.dp, h.dp), state = mutablePreferencesOf(WeatherWidgets.KEY_DATA to sample.toJson(), WeatherWidgets.KEY_MODE to "A"))
    }

    private fun shots() = listOf(
        shot("widget_41_preview", 340, 104, Weather41()),
        shot("widget_22_now_preview", 160, 160, WeatherNow22()),
        shot("widget_22_tomorrow_preview", 160, 160, WeatherTomorrow22()),
    )

    private companion object { const val DPI = 480 }
}
