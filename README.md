# 臺中交通檢舉小幫手 (Taichung Traffic Report Helper)

專為**臺中市交通違規檢舉**打造的一站式 Android App（針對 **POCO F7 Ultra / 16GB RAM / Android 10+** 最佳化），把「找時間、查地圖門牌、認車牌、剪影片、填臺中官網表單」全部自動化與簡化。

---

## 核心功能一覽

1. **一鍵匯入影片，全自動解析 3 大麻煩資料**
   - **自動抓發生時間**：依優先順序整合「影片浮水印 OCR（Google ML Kit 離線引擎）→ MP4 內嵌 GPS 衛星時間 → 行車記錄器檔名（支援 Mio / Garmin / Viofo / 70mai / DOD / Polaroid / Masigo / Pixel）→ MP4 中繼資料」，並自動套用台北時區（UTC+8）與計算 **檢舉期限倒數（官網受理今天往前 6 天內，含違規日共 7 日）**。
   - **自動抓 GPS 軌跡 & 反查臺中門牌**：記憶體安全串流掃描 MP4 內嵌 **NMEA 0183 (`$GPRMC/$GNRMC/$GPGGA`)**、**Novatek `freeGPS ` 二進位軌跡**、**ISO-6709 座標** 與 **影片浮水印座標 OCR**（亦支援手動匯入外掛 `.nmea / .gpx / .srt` 檔），並自動反查拆解為臺中檢舉系統專用結構化欄位：**行政區（臺中 29 區）、路段、巷、弄、號、之、公里數（如台74線）、交叉路口**。
   - **AI 離線辨識臺灣車牌**：透過裝置端 ML Kit 搭配多區域 ROI 掃描與臺灣車牌規則校錯（支援新式 7 碼 `ABC-1234`、舊式 6 碼、白/黃/紅牌機車、電動車、微型電動二輪車），自動拆成臺中官網所需的**車牌1 / 車牌2**並推斷車種；若前車太遠，還可直接於暫停畫面上**手指拖曳框選放大 2.5 倍辨識**！

2. **Snapdragon 硬體加速剪輯 & 臺中 100MB / 5 檔規範防護**
   - 採用 **AndroidX Media3 (ExoPlayer + Transformer)** 直接呼叫手機硬體 H.264 編碼器剪輯，支援 `-5s / -0.5s / +0.5s / +5s` 精準微調。
   - **鎖定違規秒數一鍵同步**：按一下即可將目前播放秒數同步更新發生時間、GPS 軌跡位置與前後預設剪輯區間（預設前後 10 秒）。
   - **智慧位元率控管**：依據臺中檢舉系統規範（合計上限 100 MB、最多 5 個檔案），自動計算高畫質且不超標的位元率（確保車牌與時間浮水印清晰可辨），並可擷取最多 4 張**未修圖原始截圖**，同時匯出備份到手機 `Movies/TaichungTrafficReport` 與 `Pictures/TaichungTrafficReport`。
   - **前後鏡頭一起剪**：檔名看得出是同一段錄影的前、後鏡頭時，剪輯會把兩支剪成相同區間，並一起控制在 100 MB 內（區間太長、預估會超過時，剪輯前會先提醒）。官網不接受的格式（例如行車記錄器的 `.TS` 原檔）會轉成 MP4，轉檔前不會附上官網。

3. **2024 修法後臺中可檢舉項目庫 & 官網內建填表助手**
   - 內建《道路交通管理處罰條例》第7條之1 現行開放檢舉分類（未打方向燈、闖紅燈、不禮讓行人、跨越雙黃/雙白線、逆向、台74線違規行駛路肩、嚴重違停等）及「8 大微罪不開放檢舉（請撥 110）」防呆提醒。
   - 自動生成 200 字內警方好審核的「違規事實說明」。
   - 內建瀏覽器開啟官方 **[臺中市政府警察局交通違規檢舉專區 (`https://tvrweb.police.taichung.gov.tw/#/wCase`)](https://tvrweb.police.taichung.gov.tw/#/wCase)**：
     - **一鍵帶入欄位**：將已解析的車牌、日期時間、地點、說明與本機加密儲存的檢舉人資料帶入網頁欄位，行政區、路段、交叉路口、違規事實等下拉選單也會自動選好；帶不進去的項目會列出原因。
     - **一鍵上傳本案素材**：點選網頁上傳檔案時可直接挑選已剪輯好的 MP4 與截圖。
     - **合規聲明**：本 App **絕不繞過任何驗證碼（CAPTCHA）、簡訊驗證或法定具名聲明**，所有送件皆由使用者親自確認、輸入驗證碼並送出。

4. **隱私、資安與 App 內自動更新**
   - 檢舉人個人資料（姓名、身分證字號、電話、Email、地址）使用 **Android Keystore AES-256-GCM** 硬體金鑰加密存於本機，不設任何雲端伺服器、不上傳個資。
   - **GitHub Releases 自動更新**：App 啟動時每 6 小時自動檢查 GitHub Releases 是否有新版 APK（亦可在「設定 → 立即檢查 GitHub 新版本」手動觸發），驗證 HTTPS 官方網域與 SHA-256 後直接下載並呼叫 Android 安裝器原地升級。
   - 支援從相簿或檔案管理器直接「分享影片」到本 App，自動建立草稿並開始解析。
   - 與行車記錄器 App [Recora](https://github.com/ShiKi5473/Recora) 連動：播放時停在違規的那一刻，按「更多 → 交通違規檢舉」，就會帶著該時刻、錄影時間與 GPS 座標建立案件，也可以前後鏡頭一起帶入。

---

## 安裝到 POCO F7 Ultra 的步驟

> **從 v1.1.1 或更早版本升級注意**：改用正式發行金鑰簽章後，與舊版（debug 簽章）不相容，**第一次升級必須先移除舊版再安裝**（移除會清除 App 內的案件與檢舉人設定，請先記下未送出的案件；已匯出到手機相簿／`Movies` 的素材不受影響）。完成這次重裝後，往後版本即可直接覆蓋更新。

編譯／下載的 APK：
- **一般安裝（推薦）**：直接到 GitHub Releases 下載正式簽章版 `TaichungTrafficReport-v*.apk`。
- **本機開發測試**：`app/build/outputs/apk/debug/app-debug.apk`。
- **本機 Release 建置**：未設定下列 4 個簽章環境變數時，Gradle 只會產出未簽章的 `app/build/outputs/apk/release/app-release-unsigned.apk`（無法直接安裝到手機）；有設定環境變數時才會產出已簽章的 `app-release.apk`。

### 方式一：透過 USB + `adb` 安裝（本機測試）
```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

### 方式二：直接傳到手機安裝
1. 從 GitHub Releases 下載正式簽章版 APK（或本機已簽章的 `app-release.apk` / `app-debug.apk`）傳至 POCO F7 Ultra。
2. 在手機檔案管理點擊 APK，允許「安裝未知應用程式」即可安裝。

---

## 本機開發與建置指令

```powershell
# 執行全部單元測試
.\gradlew.bat testDebugUnitTest

# 建置 Debug APK
.\gradlew.bat assembleDebug

# 建置 Release APK (R8 混淆壓縮最佳化)；沒有設定下列環境變數時產出未簽章的 APK
.\gradlew.bat assembleRelease
```

### 發版簽章

推送 `v*` 標籤會由 GitHub Actions 建置、簽章並發佈。正式版一律用同一把金鑰簽章（手機才能直接覆蓋更新），不使用 debug 金鑰；
需在 Repository secrets 設定下列 4 項，缺少任何一項就會停止發版：

- `RELEASE_KEYSTORE_BASE64`：keystore 檔案的 Base64
- `RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`

發版順序：更新 `versionCode` 與 `versionName` → 推送 `main` → 等 CI 通過 → 再推送 `v*` 標籤。

本機要簽章時，另以環境變數 `RELEASE_KEYSTORE_PATH` 指定 keystore 路徑，其餘 3 項同名。

---

## 法規小提醒
- 依《道路交通管理處罰條例》第7條之1規定，民眾檢舉須於**違規行為終了日起 7 日內（含違規當日，臺中官網僅受理今天往前 6 天內）**提出。
- 證據影像須為原始清晰畫面並保留正確日期時間戳記，切勿塗改影像或提供雲端連結。
- 涉及立即危險（如酒駕、惡意逼車）或未開放網路檢舉之微罪（如紅黃線臨停），請直接撥打 **110**。
