# APK-Weather（79 號：安卓天氣小工具）

> 所有 AI 共用的專案說明書。Claude 透過 `CLAUDE.md`（`@AGENTS.md`）讀這份。

## 專案目的

倬的 Android 桌面天氣小工具，同時提供語音總控（`tw.hoonsor.voicehub`，42 號）每晚播報用的「明天天氣＋穿著建議＋空品警戒＋颱風影響」資料。

## 目前階段

第 5 階段分版實作。FEATURES（F01～F23）、AGENT_API、DESIGN 都已由倬確認（2026-11-10）。版本計畫見 `PROJECT_STATUS.md`。

## 關鍵設計決策＋原因

| 決策 | 原因 |
|---|---|
| 定位、預報、穿著判斷都在天氣 APP；語音總控只呼叫 Agent API | 小工具本來就需要定位；定位權限只放一支 APP；語音總控不寫死任何 APP |
| 晚間播報併進語音總控既有的「明天行程提醒」（預設 21:00） | 只有一段播報，避免兩支 APP 搶著說話 |
| 主資料來源：中央氣象署開放資料（鄉鎮預報、颱風）；備援 Open-Meteo | 台灣鄉鎮準確度最好、有降雨機率與體感；Open-Meteo 免金鑰、可直接用經緯度 |
| 空品：環境部開放資料（AQI 預報＋測站即時值） | 官方來源、有明天預報 |
| 穿著建議、颱風影響判斷用本機規則，不送 AI | 結果固定、可測試、不花額度、不會亂講 |
| 播報地點依「明天要不要上班」決定（上班日唸學校，其他唸家／目前位置） | 晚上人在家，但明天白天在學校 |
| 家、學校地點只存在 APP 設定，不進 repo | 個資（住址） |

## 技術棧

Kotlin、minSdk 30／targetSdk 35、Compose＋M3、Jetpack Glance（小工具）、WorkManager（背景更新）、套件名 `tw.hoonsor.weather`、正式版＋LAB 版、共用簽章、GitHub Actions 編譯、共用 SDK `HoonsorAgent.kt`。不用 Room（資料量小，快取用 JSON 檔）、不用 Google Play 定位服務（用系統 LocationManager）。

## 建置與測試

```powershell
$env:JAVA_HOME="C:\Users\hoonsor\.jdks\jbr-21.0.11"; .\gradlew.bat testProdDebugUnitTest assembleProdDebug assembleLabDebug
```
- 不要用 Android Studio 內附的 JBR 25（Gradle 8.11 不支援）；`local.properties` 只在本機（指向 Android SDK），不進 Git
- CI：`.github/workflows/build.yml`（相容檢查 → 單元測試 → 正式版＋LAB 版；main → latest、vX.Y.Z tag → Release）；共用簽章由 Secrets 提供
- 改了 Agent API 動作：同步 `agent/WeatherAgentCatalog.kt`、`docs/agent-manifest.json`（ManifestTest 會比對，`status`／`version` 不比）、`docs/AGENT_API.md`、語音總控 `docs/manual/MANUAL.md`

## 目錄

```
app/src/main/java/
├─ tw/hoonsor/agent/HoonsorAgent.kt   共用 Agent SDK（從語音總控複製，不要在這裡改）
└─ tw/hoonsor/weather/
   ├─ App.kt    Graph 單例（Repository、Settings、Vault）；Application 建通知頻道與排程
   ├─ domain/   純邏輯（不 import android）：Models、Snapshot、Clothing（F06）、TyphoonImpact（F11）、Workday（F07/F08）、Broadcast（播報句）、Aqi、WeatherIcon、Sun（日出日落）
   ├─ data/     Repository（唯一入口：地點、快照快取、颱風、空品、辦公日曆、停班停課、報告）
   │            Sources（所有連線）、*Parse（純解析：CwaParse、Parsers.kt、SnapshotJson、JsonX 寬鬆讀取）
   │            Settings（settings.xml）、Vault（授權碼，Keystore AES-GCM，不備份）、Locator（LocationManager＋Geocoder）
   ├─ widget/   WidgetData（小工具內容，純資料）、WeatherWidgets（Glance：4×1 A／C、2×2 現在、2×2 明天、ToggleMode）
   ├─ agent/    WeatherAgentCatalog（describe）、AgentProvider（11 個動作，含 log_upload）
   ├─ work/     Scheduler、RefreshWorker（定時更新＋小工具＋突發通知）、MorningWorker（F19）、Alerts、Notifier
   ├─ backup/   Backup（分享、存下載、SAF 存檔、匯入合併／取代、匯入前自動備份與復原）
   └─ ui/       MainActivity（畫面切換、權限、檔案選擇、朗讀）、HomeScreen、SettingsScreen、HealthScreen（含 API 測試台）、Common、theme/Palette
app/src/test/   JVM 測試：穿著、颱風、辦公日曆、播報句、解析器（照文件手寫的範例）、小工具內容、manifest 一致性
docs/           FEATURES、DATA_SOURCES、AGENT_API、agent-manifest.json、DESIGN、design/mockups.html
```

## 共用模組（hoonsor-kit，勿直接改，改模組庫 `D:\01-Project\44-共用模組庫`）

- `tw/hoonsor/backup/`（android-auto-backup 1.1.0）：每日自動備份、自選資料夾。來源 `backup/Backup.kt` 的 `WeatherBackupSource`（appName `Weather`／`Weather-LAB`、zip），內容用 `Backup.writeStable`：跟手動備份同一個 backup.json 格式，但不寫 exportedAt 與 APP 版本、zip 項目時間固定（輸出可重現，AutoBackupStableTest 驗）。還原沿用「匯入（合併／取代）」
- `tw/hoonsor/log/`（android-logkit 1.1.0）：`Graph.initLog`（App.onCreate 第一行，`Graph.init` 也會呼叫，因為 AgentProvider 比 Application 早建立）；設定頁 `ui/BackupLogSections.kt`（「傳給 Claude」按鈕、自動上傳開關）；語音動作 `log_upload`（AgentProvider 直接同步呼叫 `HLog.upload`）

## Log 規則（android-logkit）

- 用 `HLog.i/w/e(tag, msg[, e])`；HLog 會鏡像到 logcat（標籤 `H/<tag>`）
- **不記座標、鄉鎮、地址、地點名稱、授權碼、網址**（網址含授權碼）；定位只記有沒有拿到、provider、精度、新舊
- 現有記錄點：`work/Work.kt`（RefreshWorker 開始／每個地點失敗／結束與耗時、MorningWorker、Scheduler 重排、Alerts 發通知與降雨判斷、Notifier 沒權限或失敗）、`data/Repository.kt`（抓天氣成功的來源與筆數、失敗與改用舊快取、氣象署失敗改 Open-Meteo、定位結果、颱風失敗）、`data/Sources.kt`（HTTP 錯誤碼、連不上）、`agent/AgentProvider.kt`（execute 動作名、dryRun、結果碼、耗時、例外）、`widget/WeatherWidgets.kt`（pushAll 更新幾個、切換地點、失敗）、`backup/Backup.kt`（匯入）、`ui/MainActivity.kt`（設定頁測試失敗）
- 新增背景工作、資料來源、通知時照同樣方式補記錄點

## 絕對不要重踩的坑

- **小工具的點擊（ActionCallback）不能等網路或定位**：Android 一次只處理一個點擊，onAction 沒結束前後面的點擊都排隊，使用者會覺得連點沒反應、最後一口氣連跳（v0.11.3 修）。onAction 只讀快取、更新畫面就結束；抓資料丟 `Graph.appScope` 背景。
- Gradle 不能放中文路徑：程式碼一律在 `D:\dev\APK-Weather`
- ColorOS 會擋背景排程與小工具更新：健康檢查頁要引導「電池不限制」「自啟動」「關聯啟動」
- 背景定位需要「一律允許」；沒給時退回「最後已知位置＋常用地點」，不能讓小工具空白
- 桌面小工具不能偵測滑動手勢（Glance／RemoteViews 只有點擊）；4×1 的 A／C 版面切換用右側圓點的點擊（actionRunCallback 改該 widget 的 Glance state），每個 widget id 各自記住版面
- 小工具內容只能由 `WeatherWidgets.pushAll()` 寫進 Glance 狀態（provideContent 不會自己讀檔）；圖示必須是 `res/drawable` 的 XML，由 `python tools/gen_drawables.py app/src/main/res/drawable` 產生（改圖示或色票改這支腳本再重跑）；Glance 一個 Row／Column 最多 10 個子元件
- ContentProvider 比 Application.onCreate 早建立：`AgentProvider.onCreate` 自己呼叫 `Graph.init`
- 資料格式已用 2026-11-11 的實際回應核對，存在 `app/src/test/resources/real/`，`RealDataTest` 比對。來源改格式時：設定頁「測試」會說「連線成功但解析不到」，就重抓一份實際回應換掉測試資料再修 *Parse（授權碼只在網址，不能存進檔案）
- 開發用授權碼在 `.env`（dotenvx 加密：`CWA_API_KEY`、`MOENV_API_KEY`），用 `dotenvx run -f .env -- <指令>` 帶進去；`.env`、`.env.keys` 已在 .gitignore
- 颱風路徑 W-C0034-005 會列出整個西北太平洋的颱風，只留離台灣 1000 公里內的（`TyphoonParse.relevant`）；警報 W-C0034-001 沒有警報時也會回「解除颱風警報」，要看 urgency
- 停班停課只用人事總處網頁：NCDR RSS 要登入會員
- `HoonsorAgent.PERMISSION` 是權限名稱字串，錯誤碼要用 `HoonsorAgent.PERMISSION_DENIED`
- API 授權碼（氣象署、環境部）用 Keystore 加密存在手機；開發用值走 dotenvx，絕不寫進 repo

## Always／Ask／Never

- Always：改程式前 commit；純邏輯（穿著規則、颱風距離判斷、播報文字組裝）寫 JVM 測試；動作改變時同步 `docs/AGENT_API.md`、`docs/agent-manifest.json`、語音總控 `docs/manual/MANUAL.md`
- Ask：建立 GitHub 遠端 repo、改語音總控程式、新增付費服務
- Never：把家／學校座標或住址寫進 repo 或 log；把定位送 AI；破壞 Agent API 相容規則

## 小工具預覽圖（2026-12-28 倬要求，必做）

每個桌面小工具（含之後新增的）都要有 `android:previewImage`（PNG，小工具真正的樣子、虛構資料），並保留或補上 `android:previewLayout`。倬的桌面只讀 `previewImage`，沒有就只顯示 APP 圖示。外觀改了要同一版重產。完整規則與做法：`D:\01-Project\36-Claude使用流程改善\skills\hoonsor-android-app\SKILL.md`「桌面小工具」。

重產預覽圖（只在 debug 版，會用虛構資料讓小工具自己畫，不動真實資料）：
```
gradlew :app:assembleProdDebug   # 裝到模擬器（API 31 以上）後：
adb shell am instrument -w tw.hoonsor.weather/tw.hoonsor.weather.dev.WidgetPreviewRenderer
adb pull /sdcard/Android/data/tw.hoonsor.weather/files/<名稱>.png app/src/main/res/drawable-xxhdpi/
```
- 新增小工具：在 `app/src/debug/java/…/dev/WidgetPreviewRenderer.kt` 的 `shots()` 加一筆；`previewLayout` 用 `<圖名>_layout.xml`（直接顯示那張 PNG）。
- `WidgetPreviewImageTest` 會擋下沒有預覽圖的小工具。

## 編譯與發布：GitHub Actions 不能用時改用本機（2026-12-20）

- GitHub Actions 不能用（額度用完、CI 壞掉或被擋）時，不要乾等 CI，直接在本機編譯，也可以發布：
  ```powershell
  powershell -ExecutionPolicy Bypass -File "D:\01-Project\36-Claude使用流程改善\android-build\Build-HoonsorApk.ps1" -Repo <本 repo 或 worktree 路徑> [-Publish latest|release]
  ```
- 腳本讀本 repo 的 `.github/workflows/build.yml`，跑一樣的單元測試，產生一樣檔名的 APK，放在 `build\local-dist\`。
  - `-Publish latest`：發「最新版」，commit 要先進 origin/main。
  - `-Publish release`：發 HEAD 上 `vX.Y.Z` tag 的正式版。正式 tag 仍要先問倬。
- 簽章：倬每台電腦執行一次 `Set-HoonsorSigningPassword.ps1`，密碼會用 dotenvx 加密存在本機。沒設定時只能編 debug 版，腳本會拒絕發布。AI 不讀、不解密簽章密碼，也不碰金鑰。
- 說明、檢查項目與常見坑：`D:\01-Project\36-Claude使用流程改善\android-build\README.md`。
