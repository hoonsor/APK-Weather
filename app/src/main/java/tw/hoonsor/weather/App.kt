package tw.hoonsor.weather

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import tw.hoonsor.weather.data.Repository
import tw.hoonsor.weather.data.Settings
import tw.hoonsor.weather.data.Vault
import tw.hoonsor.weather.work.Notifier
import tw.hoonsor.weather.work.Scheduler

/** 單例：ContentProvider 比 Application.onCreate 早建立，所以 AgentProvider 也會呼叫 [init] */
object Graph {
    lateinit var repo: Repository
        private set
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var ready = false

    @Synchronized
    fun init(context: Context) {
        if (ready) return
        val app = context.applicationContext
        // ContentProvider（Agent API）可能比 Application.onCreate 早，這裡也初始化 Log（重複呼叫無害）
        initLog(app)
        repo = Repository(app, Settings(app), Vault(app))
        ready = true
    }

    fun initLog(app: Context) {
        tw.hoonsor.log.HLog.init(app, if (app.packageName.endsWith(".lab")) "Weather-LAB" else "Weather")
        tw.hoonsor.backup.AutoBackup.logger = tw.hoonsor.backup.AutoBackup.Logger { msg -> tw.hoonsor.log.HLog.i("Backup", msg) }
    }

    val settings get() = repo.settings
    val vault get() = repo.vault
}

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // APP 內 Log（設定 › 問題排查紀錄 可匯出給 AI 排查）；最先初始化，後面出錯才記得到
        Graph.initLog(this)
        Graph.init(this)
        Notifier.createChannels(this)
        Scheduler.ensure(this)
        // 每日自動備份（開著才排，已排好不重排）
        runCatching { tw.hoonsor.backup.AutoBackup.ensureScheduled(this) }
    }
}
