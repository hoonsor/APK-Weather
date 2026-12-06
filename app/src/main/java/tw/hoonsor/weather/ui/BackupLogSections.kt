package tw.hoonsor.weather.ui

import android.app.Activity
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import tw.hoonsor.backup.AutoBackup
import tw.hoonsor.log.HLog
import tw.hoonsor.weather.backup.WeatherBackupSource
import tw.hoonsor.weather.ui.theme.Palette

/**
 * 設定頁「備份」裡的每日自動備份（hoonsor-kit android-auto-backup）：開關、狀態、立即備份、選擇備份資料夾。
 * 還原沿用同一區的「匯入（合併／取代）」，選自動備份的 zip 即可。
 */
@Composable
fun AutoBackupBlock() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    var on by remember { mutableStateOf(AutoBackup.isEnabled(ctx)) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val status = remember(tick, on, busy) { AutoBackup.statusText(ctx) }
    var folder by remember { mutableStateOf(AutoBackup.folderLabel(ctx, WeatherBackupSource())) }
    var custom by remember { mutableStateOf(AutoBackup.customFolder(ctx) != null) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree == null) return@rememberLauncherForActivityResult
        runCatching { AutoBackup.setCustomFolder(ctx, tree) }
            .onSuccess {
                folder = AutoBackup.folderLabel(ctx, WeatherBackupSource())
                custom = true
                message = "之後備份到：$folder"
            }
            .onFailure { message = "無法使用這個資料夾：${it.message}" }
    }

    ToggleRow(
        "每天自動備份",
        "存到 $folder，用 Dropsync 同步到 Dropbox。內容沒變就不另存，只留最近 ${AutoBackup.KEEP} 份；授權碼不備份。",
        on,
    ) { on = it; AutoBackup.setEnabled(ctx, it) }
    Body(status, Palette.mute, 12)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Btn(if (busy) "備份中…" else "立即備份", primary = true, enabled = !busy) {
            busy = true
            AutoBackup.runNowAsync(ctx) { err ->
                (ctx as? Activity)?.runOnUiThread {
                    busy = false
                    message = err?.let { "備份失敗：$it" } ?: "已備份到 $folder"
                }
            }
        }
        Btn("選擇備份資料夾") { pickFolder.launch(null) }
    }
    if (custom) Btn("改回預設資料夾") {
        AutoBackup.setCustomFolder(ctx, null)
        folder = AutoBackup.folderLabel(ctx, WeatherBackupSource())
        custom = false
        message = "改回預設資料夾：$folder"
    }
    Body("從自動備份還原：按下面的「匯入（合併）」或「匯入（取代）」，到備份資料夾選最新的 Weather-日期-時間.zip。", Palette.mute, 12)
    message?.let { Body(it, Palette.ink, 12) }
}

/**
 * 問題排查紀錄（hoonsor-kit android-logkit）：出問題時匯出一個文字檔給 AI 看。
 * 內容含 APP 版本、手機型號、背景限制、待機分組、最近的結束原因，以及背景更新、定位、資料來源錯誤、小工具、語音動作的紀錄。
 */
@Composable
fun LogBlock() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val status = remember(tick, busy) { HLog.statusText(ctx) }
    var auto by remember { mutableStateOf(HLog.isAutoUpload(ctx)) }
    val upload = remember(tick, busy) { HLog.uploadStatusText(ctx) + "\n上傳到：" + HLog.uploadFolderLabel(ctx) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        background(ctx, { c -> c.contentResolver.openOutputStream(uri)!!.use { HLog.writeReport(c, it) }; "已存檔" }) { msg ->
            busy = false
            message = msg
        }
    }

    Body(
        "記錄背景更新、定位、氣象署／環境部／Open-Meteo 連線錯誤、小工具更新與語音總控的動作，出問題時匯出給 AI 排查。" +
            "不記座標、地址與授權碼；只存在手機上，約 1 MB 後自動覆蓋舊的。",
        Palette.mute, 12,
    )
    Body(status, Palette.mute, 12)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Btn(if (busy) "整理中…" else "傳給 Claude", primary = true, enabled = !busy) {
            busy = true
            HLog.uploadAsync(ctx, HLog.REASON_MANUAL) { name, err ->
                (ctx as? Activity)?.runOnUiThread {
                    busy = false
                    tick++
                    Toast.makeText(ctx, if (err == null) "已存成 $name，Dropsync 同步後 Claude 就能讀" else "上傳失敗：$err", Toast.LENGTH_LONG).show()
                }
            }
        }
        Btn("分享 Log", enabled = !busy) {
            busy = true
            background(ctx, { c ->
                val intent = HLog.shareIntent(c)
                (ctx as? Activity)?.runOnUiThread { ctx.startActivity(intent) }
                null
            }) { msg ->
                busy = false
                message = msg
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Btn("存成檔案", enabled = !busy) { save.launch(HLog.exportName(ctx)) }
        Btn("清除") {
            HLog.clear(ctx)
            tick++
            message = "已清除"
        }
    }
    Body(upload, Palette.mute, 12)
    ToggleRow(
        "自動傳給 Claude",
        "每天一次，閃退或沒有回應後下次打開也會自動傳。存在跟每日備份同一個資料夾，只留最近 ${HLog.UPLOAD_KEEP} 份。",
        auto,
    ) { auto = it; HLog.setAutoUpload(ctx, it) }
    message?.let { Body(it, Palette.ink, 12) }
}

/** 在背景執行 work，回主執行緒呼叫 done（work 回傳 null 時訊息也是 null） */
private fun background(ctx: Context, work: (Context) -> String?, done: (String?) -> Unit) {
    Thread {
        val msg = runCatching { work(ctx.applicationContext) }.fold({ it }, { "匯出失敗：${it.message}" })
        (ctx as? Activity)?.runOnUiThread { done(msg) }
    }.start()
}
