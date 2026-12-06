# Studio 設定畫面自動截圖（GitHub Actions）

Android Build CI、PR APK、Manual APK build 三個工作流程在 APK **建置成功之後**，都會呼叫同一個可重用工作流程 `.github/workflows/studio-settings-screenshots.yml`。它在 API 36（Google APIs、x86_64、Pixel 7 外觀）的模擬器上安裝剛建好的 APK，逐頁截下 Studio 的設定畫面，打包成 artifact `studio-settings-screenshots`（保留 14 天）。截圖只放 CI artifact，不進 git。畫面只有全新設定檔的介面文字，沒有個人資料，所以公開 repo 也照常上傳。

## 耗時
模擬器在 CI 上很慢（無 GPU），兩種語言全部跑完約 20 分鐘；工作上限 40 分鐘。它是建置之後的獨立工作，不影響 APK 工作本身是否成功，但整個 workflow run 會因此變長。

## 安全與可重現
- 先用建置工作的 SHA-256 核對下載的 APK，不一致就失敗；安裝的是原封不動的同一個檔案（PR APK 與手動建置是 arm64，靠模擬器映像的 ARM 轉譯）。
- 安裝前先用 iptables／ip6tables 擋掉所有對外連線，並確認連不出去；沒擋成功就失敗。模擬器不連網，所以不會有任何真的雲端或公司 API 呼叫。
- 全新模擬器、淺色模式、字體 1.0、固定時鐘；沒有帳號、金鑰、錄音，也不下載模型。每種語言都先解除安裝再安裝，所以是全新設定。
- 經由 launcher intent 開啟 App；Studio 沒有導覽頁，直接進主畫面，再點「設定」分頁。
- 腳本不輸入任何文字，不按會連網、授權或寫入金鑰的按鈕（例如「連結 Google Drive」）。

## 怎麼截
- 腳本：`.github/scripts/studio-settings-emulator.sh`（準備模擬器）與 `.github/scripts/studio-settings-screenshots.py`（操作與截圖）。
- 每一頁截圖前，先檢查預期文字是否在畫面上；文字直接取自 `studio/src/main/res` 的字串資源（英文與 zh-Hant），所以字串被改名或消失會讓工作失敗，而不是悄悄截到錯的畫面。也會檢查 Studio 在前景，沒有 ANR 或當機對話框。
- 每個區塊或對話框都從頂端往下捲，每次捲約半個可視範圍，所以相鄰兩張有約一半重疊；捲到底（畫面不再變化）就停。
- 兩種語言各跑一次：English 與 繁體中文（zh-Hant，Richard 實際使用的語言）。
- 失敗時會把當下畫面與 UI 階層存成 `failure/screen.png`、`failure/screen.xml`，也一併上傳。

## 涵蓋的畫面（每種語言相同）
| 檔名片段 | 內容 |
| --- | --- |
| `connections` | 設定分頁：模型與連線按鈕、Google Drive（未連線）、Slack，以及其他區塊的標題 |
| `offline-models` | 離線模型：台灣用語轉換開關、模型選擇與說明、記憶體與儲存空間、下載按鈕 |
| `model-picker` | 離線語音模型清單（語言、大小、記憶體需求） |
| `recording-preferences` | 錄音偏好：鎖定畫面通知、編碼與品質、立體聲、裝置狀態、藍牙麥克風、Android 音訊庫、來電暫停、位置、檔名、標題顯示方式（原檔名／取代／附加）、電池、App 語言 |
| `encoder-menu` | 錄音格式選單 |
| `file-names` | 檔名與作者對話框 |
| `quick-start` / `recording-guide` | 使用說明與錄音導覽 |
| `connection-dialog` | 模型與連線對話框（空白欄位）、自動雲端轉錄開關 |
| `recording-ai-preferences` | 錄音 AI 偏好：即時間隔、重疊、即時重點、暫定文字、MP3 壓縮、摘要格式 |
| `slack-dialog` | Slack 對話框（Webhook 欄位空白） |

`index.html` 是縮圖總覽，`manifest.json` 列出每組畫面、檢查過的文字和 APK 的 SHA-256，`summary.md` 同內容會貼到 Run 摘要。

## 沒有涵蓋的狀態
這些需要帳號、金鑰或模型，違反「全新、離線、無帳號」的前提，所以不在這裡截：
- Google Drive 已登入的狀態（自動上傳、AI 備份、僅不計量網路的開關）：由 `instrumented_tests.yml` 的 Studio preview（`drive-connected.png`、`drive-backup-switches.png`）涵蓋。
- 自動雲端轉錄的同意視窗與標題附加選項：開關要先有已儲存的連線才能開啟。
- 已下載模型之後的狀態、錄音中的設定畫面（「錄音結束後即可調整」）、Android 系統的電池與語言設定頁（不是 Studio 的畫面）。

## 本機執行
腳本需要連著一台已封網的模擬器；一般請直接看 CI。`SCREENSHOT_APK` 指定 APK，`SCREENSHOT_OUT` 指定輸出資料夾（預設 `settings-gallery/`，已不在版本控制內容裡，請勿提交）。
