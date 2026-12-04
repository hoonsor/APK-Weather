package tw.hoonsor.weather.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import tw.hoonsor.weather.Graph
import tw.hoonsor.log.HLog
import tw.hoonsor.weather.R
import tw.hoonsor.weather.domain.Aqi
import tw.hoonsor.weather.domain.PlaceKind
import tw.hoonsor.weather.domain.PlacePicker
import tw.hoonsor.weather.domain.Typhoon
import tw.hoonsor.weather.ui.MainActivity
import tw.hoonsor.weather.widget.WeatherWidgets
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

/** 背景排程：定時更新（小工具、突發通知）與早上降雨提醒 */
object Scheduler {
    private const val REFRESH = "refresh"
    private const val MORNING = "morning"

    fun ensure(context: Context, replace: Boolean = false) {
        val wm = WorkManager.getInstance(context)
        val mins = Graph.settings.refreshMinutes.toLong()
        val req = PeriodicWorkRequestBuilder<RefreshWorker>(mins, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        wm.enqueueUniquePeriodicWork(REFRESH, if (replace) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP, req)
        if (replace) HLog.i("Scheduler", "重排定時更新：每 $mins 分鐘")
        scheduleMorning(context, replace)
    }

    fun refreshNow(context: Context) {
        HLog.i("Scheduler", "要求立即更新")
        WorkManager.getInstance(context).enqueueUniqueWork("refresh_now", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<RefreshWorker>().build())
    }

    fun scheduleMorning(context: Context, replace: Boolean = true) {
        val wm = WorkManager.getInstance(context)
        if (!Graph.settings.morningRain) {
            wm.cancelUniqueWork(MORNING)
            if (replace) HLog.i("Scheduler", "早上降雨提醒已關閉，取消排程")
            return
        }
        val now = LocalDateTime.now()
        var at = now.toLocalDate().atTime(Graph.settings.morningTime)
        if (!at.isAfter(now.plusMinutes(1))) at = at.plusDays(1)
        val req = OneTimeWorkRequestBuilder<MorningWorker>().setInitialDelay(Duration.between(now, at).toMinutes(), TimeUnit.MINUTES).build()
        wm.enqueueUniqueWork(MORNING, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, req)
        if (replace) HLog.i("Scheduler", "排早上降雨提醒：$at")
    }
}

class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        Graph.init(applicationContext)
        val started = System.currentTimeMillis()
        HLog.i("RefreshWorker", "背景更新開始（第 ${runAttemptCount + 1} 次嘗試）")
        val repo = Graph.repo
        val kinds = buildList {
            add(PlaceKind.CURRENT)
            if (repo.settings.place(PlaceKind.HOME) != null) add(PlaceKind.HOME)
            if (repo.settings.place(PlaceKind.SCHOOL) != null) add(PlaceKind.SCHOOL)
        }
        var ok = 0
        for (k in kinds) {
            runCatching { repo.snapshot(k, maxAgeMin = 10) }
                .onSuccess { ok++ }
                .onFailure { HLog.w("RefreshWorker", "抓天氣失敗：$k", it) }
        }
        // 小工具正在顯示的自訂地點也更新（沒在用的不抓，省流量）
        runCatching {
            WeatherWidgets.refsInUse(applicationContext).filter { it.startsWith("x:") }.forEach {
                runCatching { repo.snapshotRef(it, maxAgeMin = 10) }.onFailure { e -> HLog.w("RefreshWorker", "抓自訂地點天氣失敗", e) }
            }
        }.onFailure { HLog.e("RefreshWorker", "讀小工具地點失敗", it) }
        runCatching { Alerts.check(applicationContext) }.onFailure { HLog.e("RefreshWorker", "突發通知檢查失敗", it) }
        runCatching { WeatherWidgets.pushAll(applicationContext) }.onFailure { HLog.e("RefreshWorker", "更新小工具失敗", it) }
        val result = if (ok > 0 || kinds.isEmpty()) "成功" else "全部失敗，稍後重試"
        HLog.i("RefreshWorker", "背景更新結束：$ok/${kinds.size} 個地點成功，$result（${System.currentTimeMillis() - started} ms）")
        return if (ok > 0 || kinds.isEmpty()) Result.success() else Result.retry()
    }
}

class MorningWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        Graph.init(applicationContext)
        HLog.i("MorningWorker", "早上降雨提醒觸發")
        runCatching { Alerts.morning(applicationContext) }.onFailure { HLog.e("MorningWorker", "早上降雨提醒失敗", it) }
        Scheduler.scheduleMorning(applicationContext)
        return Result.success()
    }
}

/** 突發通知（F18）與早上降雨提醒（F19） */
object Alerts {
    suspend fun check(context: Context) {
        val repo = Graph.repo
        val s = repo.settings
        if (s.notifyTyphoon) {
            val t = repo.typhoons().list.firstOrNull()
            if (t != null && t.warning == Typhoon.Warning.SEA_LAND) {
                val mine = listOfNotNull(s.place(PlaceKind.HOME), s.place(PlaceKind.SCHOOL)).map { it.county }.filter { it in t.landWarningCounties }
                if (mine.isNotEmpty() && s.notifiedOnce("land_${t.name}_${LocalDate.now()}")) {
                    HLog.i("Alerts", "發颱風陸上警報通知：${t.name}")
                    Notifier.show(context, Notifier.ALERT, 1, "${t.kind}${t.name}：陸上警報", repo.typhoonText(t, short = false))
                }
            }
        }
        if (s.notifyAir) {
            val kind = repo.autoKind()
            val a = repo.cached(kind)?.airTomorrow
            if (a != null && a.aqi > 200 && s.notifiedOnce("air_${LocalDate.now().plusDays(1)}")) {
                val lv = Aqi.level(a.aqi)
                HLog.i("Alerts", "發空品警戒通知：明天 AQI ${a.aqi}")
                Notifier.show(context, Notifier.ALERT, 2, "明天空氣品質${lv.color}", "${a.area}明天預報 AQI ${a.aqi}，${lv.effect}，${lv.advice}。")
            }
        }
    }

    suspend fun morning(context: Context) {
        val repo = Graph.repo
        val today = LocalDate.now()
        val kind = PlacePicker.auto(repo.calendar().isWorkday(today), repo.settings.place(PlaceKind.HOME) != null, repo.settings.place(PlaceKind.SCHOOL) != null)
        val snap = repo.snapshot(kind, maxAgeMin = 60)
        val d = snap.day(today) ?: return
        val rain = maxOf(d.rainDay ?: 0, d.rainNight ?: 0)
        HLog.i("Alerts", "早上降雨判斷：$kind 降雨機率 $rain%" + if (rain < 30) "，不提醒" else "，發通知")
        if (rain < 30) return
        val where = when (kind) { PlaceKind.SCHOOL -> "學校"; PlaceKind.HOME -> "家裡"; else -> snap.town.name }
        val verb = if (rain >= 50) "記得帶傘" else "帶把折傘"
        Notifier.show(context, Notifier.RAIN, 3, "今天${where}可能下雨", "${where}（${snap.town.name}）今天降雨機率 $rain%，$verb。")
    }
}

object Notifier {
    const val ALERT = "alert"
    const val RAIN = "rain"

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(ALERT, "颱風與空品警戒", NotificationManager.IMPORTANCE_HIGH).apply { description = "颱風陸上警報、明天空品紫色以上" })
        nm.createNotificationChannel(NotificationChannel(RAIN, "早上降雨提醒", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "出門前，今天會下雨才提醒" })
    }

    fun canNotify(context: Context) = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun show(context: Context, channel: String, id: Int, title: String, text: String) {
        if (!canNotify(context)) {
            HLog.w("Notifier", "沒有通知權限，通知 $channel#$id 無法顯示")
            return
        }
        val pi = PendingIntent.getActivity(context, id, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.ic_notify).setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(pi).setAutoCancel(true).build()
        runCatching { NotificationManagerCompat.from(context).notify(id, n) }.onFailure { HLog.e("Notifier", "通知 $channel#$id 顯示失敗", it) }
    }
}
