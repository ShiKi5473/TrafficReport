# 架構設計文件 (ARCHITECTURE.md)

## 1. 技術選型

| 層級 | 技術選型 | 選用理由 |
|---|---|---|
| 語言 / UI | Kotlin + Jetpack Compose (Material 3) | 現代宣告式 UI、低樣板、在 POCO F7 Ultra 高刷螢幕流暢度極佳 |
| 影片播放與剪輯 | AndroidX Media3 (`ExoPlayer` + `Transformer`) | 直接呼叫 Qualcomm Snapdragon 硬體 MediaCodec，無 FFmpeg 體積膨脹與授權疑慮 |
| 離線 OCR | Google ML Kit Text Recognition v2 (Latin) | 完全離線執行、體積小、延遲低，精準識別車牌英數、時間浮水印與 GPS 座標 |
| 本機資料庫 | Room 2.7.1 + KSP | 強型別離線案件草稿與送件歷史管理 |
| 個資加密 | Android Keystore (AES-256-GCM) + DataStore | 硬體級金鑰保護實名制檢舉人個資，無已棄用加密庫依賴 |
| 地理反查 | Android `Geocoder` + OSM Nominatim 備援 | 離線優先使用 Google 地址庫，失敗時自動降級至 Nominatim 並遵守 1 req/s 頻率限制 |
| 官網填表整合 | Android `WebView` + 表單狀態帶入 JS + `FileProvider` | 直接在官方 `tvrweb.police.taichung.gov.tw/#/wCase` 協助帶入欄位與快速選檔，同時將驗證碼與最終送出保留給使用者 |

---

## 2. 模組結構

```text
tw.taichung.trafficreport
├── data/
│   ├── model/         # TaichungDistricts, ViolationCatalog(2024+), VehicleType, ReportCase, ReporterProfile
│   ├── local/         # Room AppDatabase/Dao/Entity, Keystore AES-256-GCM ReporterProfileStore
│   └── repository/    # ReportRepository (CRUD + 刪除連帶清理本機剪輯檔)
├── engine/
│   ├── dashcam/       # DashcamAnalyzer, Mp4GpsExtractor(NMEA/Novatek/ISO6709), NmeaParser, DashcamFilenameParser, TimestampOcrParser
│   ├── plate/         # TaiwanPlateParser(校錯/分類), VideoOcrAnalyzer(多ROI+自訂框選放大)
│   ├── geo/           # TaichungAddressParser(29區/門牌/台74公里/路口), ReverseGeocoderService
│   ├── media/         # VideoTrimmerEngine(Media3硬體剪輯+位元率控管), EvidencePackager(匯入暫存+截圖+官網附檔+MediaStore匯出), EvidenceVideoRules(官網格式/前後鏡頭配對/容量分配)
│   └── portal/        # TaichungPortalConfig, PortalAutofillScript(讀寫官網 Vue 表單狀態), PortalFormMatcher(比對官網下拉選項), PortalAutofiller(帶入流程)
└── ui/
    ├── theme/         # Material 3 Light/Dark 主題
    ├── navigation/    # Compose Navigation + 支援相簿 ACTION_SEND 分享影片直達編輯器
    ├── viewmodel/     # CaseListViewModel, EditorViewModel, SettingsViewModel
    └── screens/       # HomeScreen, CaseEditorScreen(4分頁), PortalWebViewScreen, SettingsScreen
```

---

## 3. 行車記錄器解析資料流

```text
匯入 MP4 (SAF / 相簿分享)
   ├─► MediaMetadataRetriever ──► 影片時長 / 解析度 / ISO-6709 座標 / MP4 建立時間
   ├─► DashcamFilenameParser  ──► 檔名日期時間 (支援 Mio/Garmin/Viofo/70mai/DOD/Pixel)
   ├─► Mp4GpsExtractor (串流)  ──► 256KB 分塊掃描 NMEA ($GPRMC/$GNRMC/$GPGGA) + Novatek freeGPS 軌跡
   └─► VideoOcrAnalyzer (ML Kit)
          ├─► 上下浮水印條 ──► 影片日期時間 + 浮水印座標 OCR
          └─► 路面多 ROI   ──► 候選車牌 (多影格投票 + 截圖縮圖 + 框選放大 2.5x OCR)
                  ▼
     最佳時間融合 (浮水印 OCR > GPS 衛星時間 > 檔名 > MP4)
     最佳座標融合 (MP4 軌跡對應秒數 > 浮水印 GPS > ISO-6709)
                  ▼
     ReverseGeocoderService ──► TaichungAddressParser ──► 臺中 29 區 / 路段 / 巷弄號 / 路口
```

---

## 4. 安全性與合規設計

1. **禁止繞過驗證機制**：`PortalAutofillScript` 只寫入官網表單的 `vilcase` 資料欄位（不含真人驗證與聲明勾選狀態），絕不自動勾選法律聲明核取方塊或觸發送出按鈕。
2. **防止腳本注入**：所有寫入 WebView JS 的使用者欄位均透過 `JSONObject` 與 `JSONObject.quote(...)` 嚴格跳脫。
3. **WebView 隔離**：禁止 `allowFileAccess` 與混合內容（`MIXED_CONTENT_NEVER_ALLOW`），僅允許 `police.taichung.gov.tw` / `taichung.gov.tw` 網域於內建視窗瀏覽，其餘外部連結導向外開瀏覽器。
4. **記憶體安全**：MP4 二進位 GPS 掃描採 256KB 串流視窗加 512B 重疊緩衝（上限掃描 180MB），不將大型 4K 行車記錄器檔案整檔讀入記憶體。
