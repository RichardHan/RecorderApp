# OpenRouter Recorder

一支從頭重寫（clean-room）的 Android 錄音 App，原始碼在 [`studio/`](studio/)，Gradle 專案是 `:studio`，
Application ID 為 `io.github.richardhan.voicenote`。這個 repo 現在只保留這一支 App；原本從上游 fork 下來的
舊版 `:app`（`com.eva.recorderapp`）及其 `core/`、`data/`、`feature/` 等模組已移除，需要時可在 git 歷史中找到。

[原版與 Studio 功能對照及資料搬移](docs/ci/studio-replacement.md)

## 功能

- 背景錄音支援 AAC、Opus、AMR-NB、AMR-WB 和可調位元率。可從通知暫停、繼續及儲存。可選擇來電暫停，以及加入裝置最近取得的位置。
- AAC 與 Opus 可選立體聲，藍牙麥克風可在錄音偏好中啟用。即時 AI 與 AMR 使用單聲道。可選擇將錄音另存到 Android 音訊庫，供其他播放器使用。
- 錄音畫面可設定錄音與剪輯的檔名前綴、日期時間或流水號及預設作者。AMR 的作者保存在 Studio；支援標籤的音訊格式會寫入音檔。
- 錄音庫可搜尋名稱與逐字稿，按建立日期、時長、名稱、大小正反排序，依日期篩選及多選分享、分類或丟入垃圾桶。
- 播放支援媒體通知、跳秒、靜音、重播、略過靜音與可微調的播放速度。可為錄音命名、分類、加到最愛、寫筆記、分享，或移到垃圾桶後還原。錄音和播放時皆可加入書籤並匯出 CSV。
- 可下載 SenseVoice、Qwen3-ASR（0.6B 或 1.7B）、FireRedASR2 AED 或 Vosk 小模型，在裝置上進行即時辨識或重轉音檔。即時辨識會儲存 16 kHz 單聲道 WAV。逐字稿可編輯並匯出 TXT、Markdown；有分段時間的稿件也可匯出 SRT 與 WebVTT。
- 透過 OpenRouter 或自訂 HTTPS 端點做雲端轉錄，送出前會先確認，並顯示模型、耗時與服務回報費用。
- 匯入音檔與 YouTube 連結（也可從其他 App 分享 `audio/*` 或連結進來）。
- 剪輯可保留或刪除區段、預覽、復原與重做。可從目前播放位置或書籤選取片段，回到來源錄音。AAC 音軌可直接另存為 M4A，AMR-NB／WB 保留原編碼；其他格式可選 AAC 或 16 kHz 單聲道 WAV。
- 錄音或播放中可拍照、選取照片、加說明並跳回該時間。照片保存在 App 私有目錄。
- Studio 會在 Drive 驗證成功後顯示「已連線」、帳戶及驗證時間。可在設定按「驗證連線」，或手動或自動上傳錄音。預設備份至「RecorderApp Uploads」，也可在 Drive 設定選擇既有可寫資料夾或「我的雲端硬碟」最上層。已上傳的檔案不會自動搬移。選取舊版資料夾只指定後續備份位置。Google Cloud 專案需啟用 Drive API（選擇既有資料夾另需 Google Picker API），並登記 Studio 的套件名稱及安裝版簽章 SHA-1。Slack 支援手動分享逐字稿，也可在 Slack 設定開啟錄音更新，之後按下開始錄音便會依設定傳送。
- 雲端轉錄支援 Audio API、Chat Completions 及 Gemini 原生格式。分段模式可重用已完成的結果。使用者可單獨啟用錄音後自動轉錄、摘要及標題。
- 自動轉錄與摘要不會寄信。逐字稿、摘要及會後草稿可各自點「預覽郵件草稿」，確認內容並填收件者，再開啟郵件 App 自行送出。轉錄供應商與已啟用的 Drive 備份仍各自依原設定運作。
- 本機離線摘要（LiteRT-LM，模型下載到 App 私有空間）。
- 離線全文搜尋已存的逐字稿（中英日，不呼叫任何 API）。
- 離線發言者時間軸（sherpa-onnx），可命名發言者、篩選並匯出 UTF-8 文字。
- 介面支援英文、繁體中文、簡體中文、日文、西班牙文、德文、土耳其文、印地文和孟加拉文，並有深色模式。

可從桌面小工具、快速設定和捷徑進入錄音或最近檔案。錄音總覽可多選逐字稿、比較內容、提問及匯出 ZIP。「問這段錄音」支援在確認後傳送逐字稿與最近問答給自選的對話模型，並可查看回答引用的原文段落。使用者可選擇用 Android Keystore 儲存連線。

錄音畫面可開啟系統語言與背景錄音電池設定。剪輯時可從波形查看所選區段的範圍。錄音小工具顯示經過時間，另有可翻頁的最近錄音小工具，可查看標題、長度、大小與最愛。批次匯出的 ZIP 包含逐字稿、單筆問答、會議成果與 `index.csv`；索引會列出所選範圍內沒有逐字稿的錄音。

## AI 備份與還原

- 在錄音詳情選「匯出這段錄音的 AI 備份」可儲存 `.studio-ai.json`。它包含逐字稿與歷史版本、摘要、雙語對照、章節、決議、待辦、後續草稿、單筆問答、時間軸與已存的會議重點。音檔另外儲存。
- 在 Drive 設定開啟「Drive 同時備份 AI 成果與單筆問答」，往後手動或自動上傳錄音時會將 AI 備份存到相同目的地。啟用時也會加入 Studio 已確認備份到該帳戶與資料夾的錄音。舊版未留下目的地狀態者，可再按一次備份加入。Android 約每六小時排程更新已加入的錄音，實際時間依網路與系統背景限制。關閉此選項即可停止更新。
- 換機時先匯入相同音檔，再於該錄音選「還原 AI 備份到這段錄音」，透過 Android 檔案選擇器選本機或 Drive 裡的 JSON。Studio 會核對音檔 SHA-256，並保留裝置上已有的不同版本。每份成果備份最多 24 MiB。帳戶、金鑰與錄音照片不在這份 AI 備份內。
- 跨錄音問答在錄音庫回顧中單獨匯出和還原，亦可在該處讀取已還原的歷史問答。舊版私有問答的移轉方式見下節。

## 從舊版匯入錄音

舊版 1.7.15 移轉版可在「設定 → 檔案 → 匯出錄音到 Studio」儲存錄音庫 ZIP。在 Studio 0.7.0 的「錄音檔 → 匯入 → 匯入舊版 RecorderApp 完整錄音庫 ZIP」開啟它。每筆音訊以 SHA-256 核對；中斷後可重選相同 ZIP，已匯入錄音上的編輯會保留。錄音、分類、最愛、書籤、筆記、照片、逐字稿、摘要、待辦及聊天隨錄音匯入。原版已存的剪輯會帶入來源連結，後續草稿、章節和決議可在 AI 會議工具開啟。較早的會議文件與原始時間戳可在錄音詳情的「已匯入的會議資料」檢視。安裝移轉版需要和舊 App 相同的套件及簽章，Drive、Slack 與模型金鑰需在 Studio 設定。較舊版本也可使用下列匯入方式。

OpenRouter Recorder 會與舊版 RecorderApp 並存。要搬移錄音，可在舊版分享音檔給 OpenRouter Recorder，再按「匯入」；也可以在新 App 按「選取音檔」，一次選取多個檔案。支援舊版錄製的 M4A、Ogg Opus、AMR 窄頻與寬頻音檔。匯入會複製音訊，原始檔仍在原處。舊版匯出的文字、SRT 或 WebVTT 可在相對應的錄音按「匯入逐字稿」，保留字幕時間。舊版「匯出全部逐字稿與摘要」的 ZIP 可直接從 Studio 錄音詳情的「匯入舊版 RecorderApp ZIP」讀取。請選對舊版錄音，ZIP 未記錄音檔指紋。匯入會保留舊版文字內容與摘要。

若要連舊版私有問答一起帶走，保留舊 App，在舊手機上匯出上述 ZIP 到電腦。GitHub 固定簽章的舊版 debug APK 可用 USB 偵錯，在已授權的電腦執行以下指令。工具只向舊 App 讀取 ZIP 索引中各筆錄音的問答，不需網路，原始 ZIP 和手機資料都保留。將產生的 ZIP 選入 Studio 即可查看原問答及跳回有時間戳的引用。正式版若停用 Android 的 `run-as`，仍可移轉一般 ZIP 中的逐字稿與摘要。帳戶授權需在 Studio 重新設定。

```sh
python3 tools/migrate_legacy_chats.py legacy-export.zip studio-migration.zip
```

## 建置

需求：JDK 17、Android SDK（platform `android-37.0`、build-tools `37.0.0`）。在 repo 根目錄執行：

```sh
./gradlew test lintDebug assembleDebug
```

Debug APK 輸出在 `studio/build/outputs/apk/debug/studio-debug.apk`。只要 arm64 且壓縮 native 函式庫的側載版：

```sh
./gradlew assembleDebug -Parm64Only=true -PcompressNative=true
```

sherpa-onnx AAR 由 Gradle 從官方 GitHub release 下載，SHA-256 固定在 `gradle/verification-metadata.xml`。

## CI（`.github/workflows/`）

| Workflow | 觸發 | 內容 |
|---|---|---|
| `android_build_ci.yaml` | push／PR 到 `main` | `lintDebug assembleDebug bundleRelease`，上傳 debug APK 預覽與 lint 報告 |
| `unit_tests.yml` | push／PR 到 `main` | `./gradlew test` |
| `instrumented_tests.yml` | push／PR 到 `main`、手動 | API 36 模擬器跑 `connectedDebugAndroidTest` |
| `pr-apk.yml` | push 到非 `main` 分支 | 單元測試 + arm64 debug APK artifact |
| `manual_apk_build.yml` | 只能手動 | 固定簽章的 arm64 debug APK，只上傳 artifact（不發佈 release），見 [docs/ci/manual-apk-build.md](docs/ci/manual-apk-build.md) |

## 授權

見 [LICENCE](LICENCE)；`studio/src/main/assets/licenses/` 內為第三方模型與函式庫的授權聲明。
