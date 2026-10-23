# 家庭照護分享（已實作，Room v23）

入口：設定 → 家庭照護分享。此功能使用既有 QR／SAS 配對及 LAN Noise 通道；配對本身不再授予健康資料存取權。首次配對與背景同步均經過相同的 care adapters，沒有退回整庫傳輸的分支。雙方必須使用支援 `CARE_SHARE`（wire tag 26）的版本；舊版裝置需升級。

## 使用流程與資料範圍

1. 選擇資料所屬成員、分享對象（家庭成員或配對裝置）、資料種類、起迄日期及授權有效期。家庭成員可另指定其配對裝置，或選擇僅手動匯出。配對裝置與人物的對應由分享者確認。
2. 資料期間使用裝置時區的日曆日期，含迄日，內部轉成 `[from, until)`。授權有效期另從建立時間起算，可選 1／7／30／90 天；資料期間不隨授權自動擴張。
3. 裝置分享先傳送範圍邀請，不含健康紀錄。收件者在家庭照護分享畫面確認來源與範圍後接受；下一輪同步回傳接受，之後的同步才傳資料。可從同畫面進入配對／同步入口，兩台裝置需在同一 Wi-Fi。既有背景 LAN 同步也使用此流程。
4. 收件者可查看收到的唯讀資料；任何一方皆可撤銷。變更對象、範圍或期限需要建立新授權並重新接受，不修改舊授權。
5. 手動匯出由家庭分享畫面的授權項目操作，經 `BackupManager.exportCare` 重新檢查授權，產生 `SilverBP-care-1` 格式的 JSON，再由 FileProvider 系統面板分享。此檔案是可攜的明文健康資料副本；使用者須在系統面板選擇指定對象。綁定裝置的授權尚未獲得接受時不能匯出。

| 可選種類 | 分享內容與歸屬 |
| --- | --- |
| 血壓 | 所選成員的收縮壓、舒張壓、脈搏、心律不整標記與時間 |
| 血糖 | 所選成員的 mg/dL 值、量測情境與時間 |
| 體重 | 所選成員的 kg 值與時間 |
| 用藥 | 所選成員的目前藥名／劑量、期間內實際服藥紀錄及排定時間；目前藥單僅在資料期間涵蓋現在時列出。藥名與劑量沒有歷史處方版本 |
| 飲食 | 裝置擁有者的營養素、鈉與蔬菜份數 |
| 運動 | 裝置擁有者的活動類型、時間、距離、步數、熱量及肌力訓練時長 |
| 睡眠 | 裝置擁有者的每日睡眠分鐘數 |

飲食、運動、睡眠的既有資料表沒有 memberId，故僅能授權裝置擁有者的這些資料。UI 禁用其他成員的選項，Repository 與來源 SQL 也再次限制。不存在／封存的資料成員或家庭分享對象不能建立或匯出授權；不會默認改為「我」。

不傳輸聊天、API key、設定、相片、GPS 路線、自由文字備註或其他成員資料。來源查詢僅選取明確欄位並以成員及期間限制，`:sync` 的 `CarePolicy` 在序列化前再過濾；接收端解密後驗證整份快照，超出範圍就拒絕，不能只靠 UI 篩選。

## 授權、加密與儲存

- `CareGrant` 定義來源裝置、家庭成員／裝置收件者、資料成員、種類 bitmask、資料期間、建立與到期時間、revision 與 revokedAt。固定為唯讀，沒有遠端寫入健康紀錄的權限。
- `care_grant` Entity／DAO／Repository 儲存完整序列化範圍、配對端識別、方向、接受狀態、各授權的接收 HLC 與唯讀快照。沒有指向本機 member 的 FK：遠端成員不是本機成員，且刪除本機成員不能連帶刪除防重放的撤銷紀錄。來源存在性另行強制驗證。
- Room 22 → 23 僅新增授權表與 peerDeviceId／memberId 索引。升級後授權清單為空，既有配對不自動獲得授權。已新增 `23.json`，identity hash 依本機 Room 2.7.0 compiler 的演算法核對，且先驗證可重現 v22 的 hash。
- 每個 grant 以隨機 UUID 及 revision，從既有 X25519 配對身分的 DH secret 經 HKDF-SHA256 派生獨立 AES-256-GCM 金鑰；不同 grant／revision 不共用資料金鑰。範圍與訊息 HLC 納入 AAD，隨機 96-bit nonce；外層仍使用已驗證配對金鑰的 Noise。金鑰不進 Room、JSON 匯出或備份。
- 接收端僅允許來自已配對來源、符合收件裝置及既有範圍的訊息；需先本機接受才可接收資料。各授權 HLC 阻擋重放，撤銷是不可逆的終態。未先收到邀請的撤銷也保留，防止離線舊邀請之後復活。
- 資料寫入獨立的唯讀快照欄位，不會經既有臨床資料 mapper 寫入血壓／用藥等資料表，也不會改變成員或 Health Connect 資料。快照整份替換，故來源刪除會在下次同步反映。來源不使用舊的裝置臨床 watermark 篩選，避免新授權漏掉已存在的歷史資料。
- 單一 envelope 上限 4,000,000 字元。超過時整次失敗，請縮短期間；不靜默截斷。UI 預覽顯示前 200 筆並揭露其餘筆數，儲存的快照不因此截斷。

## 撤銷、離線、換機與備份

撤銷將 revision 增加並保留撤銷紀錄，立即停止建立新的分享快照、禁止新匯出並清除本機收到的快照。下次連線傳送撤銷，接收端清除副本；重新授權產生新的 grant ID／金鑰。已開始的傳輸、已匯出檔案、截圖或收件者自行保留的副本無法收回。

到期後不再接受、傳送、匯出或顯示資料。家庭分享畫面每秒更新有效狀態，每 30 秒清理已到期快照；每次同步前也清理。App 關閉且裝置離線時不保證在到期瞬間實體刪除資料庫快照，重新開啟分享畫面／同步時清理，讀取介面仍檢查有效期。撤銷及到期判斷使用裝置時鐘。

取消配對會撤銷相關本機授權並清除本機收到的資料，再移除裝置信任材料。遠端離線或已取消配對時無法立即接收撤銷，既有副本依其到期時間失效；必要時先撤銷並同步，再取消配對。更換本機身分不能沿用原授權。

一般 `.sbpbk` 與自動雲端備份仍是使用者本人的完整還原備份，沒有家庭收件者；家庭收件者路徑僅能使用 `exportCare` 的授權投影，絕不呼叫整庫 `snapshotAll`。授權、接受狀態、配對金鑰及收到的快照都不進本人備份。成功執行 Merge／Replace 還原時，在同一交易中撤銷既有授權，保留撤銷紀錄；換機後須重新配對並授權。既有 Android 系統備份排除規則已涵蓋整個資料庫與配對金鑰，不需擴大 FileProvider 或系統備份範圍。

## 看診摘要與量測品質

看診摘要完全本機產生，維持所選成員及 7／30／90 天範圍。未知／封存成員停止載入；用藥統計只計實際服藥紀錄，不把未記錄視為漏服。異常事件沿用成員血壓分類與心律不整標記，趨勢按前後半段時間比較。最多列 6 項用藥、最近 3 筆異常並揭露省略數；長文字保留完整 Unicode 字元並壓平空白。

新增 Android `PdfDocument` A4 單頁摘要，使用 `StaticLayout` 中英換行及字級調整，超出單頁時明確失敗而不裁切內容。PDF 與畫面／文字分享使用同一份摘要文字，透過既有僅暴露 `cache/reports` 的 FileProvider 分享，包含 ClipData 與暫時讀取權限；產生與分享失敗有 UI 提示。

休息 5 分鐘與兩次量測至少間隔 1 分鐘，沿用既有 [AHA 居家量測參考](https://www.heart.org/en/health-topics/high-blood-pressure/understanding-blood-pressure-readings/monitoring-your-blood-pressure-at-home)。提醒同時呈現在拍攝與新增確認畫面。10 分鐘內任一血壓差值大於 10 mmHg 是產品的一致性提示參數，不是診斷門檻；比較同成員的緊鄰前筆，且需相同手臂、姿勢與用藥前後狀態。

新增前筆讀數、兩項差值及未滿 60 秒的提醒。使用者可仍然儲存，或返回重測（清空舊數值、相片／心律標記並更新時間，保留成員與量測條件）。編輯既有紀錄不攔截；危急讀數優先走既有儲存與提示，不被一般品質提醒延後。

## 驗證及尚待執行

- 不執行 Gradle、不連網。使用本機既有 Kotlin 2.2.10 compiler、Compose／serialization plugins、依賴與先前建置產物，對所有變更的主程式 Kotlin 檔案做離線編譯檢查；這不是完整 APK／KSP 建置。
- 相關 JVM 測試 19 項通過：摘要範圍／文字／時區／異常／Unicode、品質比較／邊界／危急優先、授權過濾／到期／撤銷，以及配對加密／範圍竄改／收件者／revision／sequence 隔離。
- AAPT2 直接編譯全部 app resources 通過；中英新字串鍵、格式參數及重複鍵檢查通過。
- SQLite 實際建立 v22 後套用 migration，與 v23 新建資料庫逐表比對欄位、索引與 FK，並確認原資料保留；10 個來源投影查詢均可執行。JSON identity hash 已核對。
- 已補 Android migration、Room Repository 雙裝置整合、唯讀隔離、撤銷／重放／到期／封存／取消配對、來源刪除、手動匯出、超範圍密文及 PDF／FileProvider 測試。
- **尚待具備環境後執行**：完整 Gradle／KSP 建置、上述 Android instrumentation 測試、兩台實機 LAN 互通，以及中英 PDF／系統分享面板的視覺驗收。本沙箱缺少 instrumentation 依賴快取，也無實機；不將這些項目宣稱為已通過。
- 未 commit、未 push。

## 改動檔案

以下以 repo 根目錄為基準；既有 FileProvider manifest 與 `file_paths.xml` 可直接沿用，未擴大存取範圍。

| 檔案 | 摘要 |
| --- | --- |
| [app/schemas/com.silverbp.android.core.db.SilverBpDatabase/23.json](../app/schemas/com.silverbp.android.core.db.SilverBpDatabase/23.json) | Room v23 完整 schema 與 identity hash |
| [app/src/androidTest/java/com/silverbp/android/care/CareGrantRepositoryTest.kt](../app/src/androidTest/java/com/silverbp/android/care/CareGrantRepositoryTest.kt) | 來源／收件端、接受、撤銷、重放、隔離及匯出整合測試 |
| [app/src/androidTest/java/com/silverbp/android/core/db/Migration22To23Test.kt](../app/src/androidTest/java/com/silverbp/android/core/db/Migration22To23Test.kt) | 22→23 結構、既有資料保留、索引及 Room DAO 驗證 |
| [app/src/androidTest/java/com/silverbp/android/core/db/RoomMigrationTest.kt](../app/src/androidTest/java/com/silverbp/android/core/db/RoomMigrationTest.kt) | 完整遷移鏈延伸至 v23 |
| [app/src/androidTest/java/com/silverbp/android/reporting/VisitSummaryPdfTest.kt](../app/src/androidTest/java/com/silverbp/android/reporting/VisitSummaryPdfTest.kt) | 中英長摘要單頁 A4 與 FileProvider URI 測試 |
| [app/src/main/java/com/silverbp/android/backup/BackupManager.kt](../app/src/main/java/com/silverbp/android/backup/BackupManager.kt) | 家庭授權匯出；還原交易撤銷既有授權 |
| [app/src/main/java/com/silverbp/android/care/CareDataSource.kt](../app/src/main/java/com/silverbp/android/care/CareDataSource.kt) | 按成員、種類、期間查詢最小健康資料投影 |
| [app/src/main/java/com/silverbp/android/care/CareGrantRepository.kt](../app/src/main/java/com/silverbp/android/care/CareGrantRepository.kt) | 授權生命週期、確認、防重放、同步接收及匯出檢查 |
| [app/src/main/java/com/silverbp/android/core/MeasurementQuality.kt](../app/src/main/java/com/silverbp/android/core/MeasurementQuality.kt) | 讀數比較結果、間隔提醒與保存決策 |
| [app/src/main/java/com/silverbp/android/core/db/CareGrantDao.kt](../app/src/main/java/com/silverbp/android/core/db/CareGrantDao.kt) | 授權觀察、讀取與 upsert DAO |
| [app/src/main/java/com/silverbp/android/core/db/CareGrantEntity.kt](../app/src/main/java/com/silverbp/android/core/db/CareGrantEntity.kt) | 本機授權與唯讀接收快照 Entity |
| [app/src/main/java/com/silverbp/android/core/db/CareGrantMigration.kt](../app/src/main/java/com/silverbp/android/core/db/CareGrantMigration.kt) | 22→23 migration：授權表及索引 |
| [app/src/main/java/com/silverbp/android/core/db/SilverBpDatabase.kt](../app/src/main/java/com/silverbp/android/core/db/SilverBpDatabase.kt) | Room 版本、Entity／DAO 及 migration 註冊 |
| [app/src/main/java/com/silverbp/android/di/ServiceLocator.kt](../app/src/main/java/com/silverbp/android/di/ServiceLocator.kt) | 授權 Repository 與備份路徑注入 |
| [app/src/main/java/com/silverbp/android/reporting/ShareFile.kt](../app/src/main/java/com/silverbp/android/reporting/ShareFile.kt) | FileProvider、ClipData 與暫時讀取權限分享 |
| [app/src/main/java/com/silverbp/android/reporting/VisitSummary.kt](../app/src/main/java/com/silverbp/android/reporting/VisitSummary.kt) | 摘要來源守衛與 Unicode／空白壓縮補強 |
| [app/src/main/java/com/silverbp/android/reporting/VisitSummaryPdf.kt](../app/src/main/java/com/silverbp/android/reporting/VisitSummaryPdf.kt) | PdfDocument／StaticLayout 單頁 A4 產生器 |
| [app/src/main/java/com/silverbp/android/sync/LanSyncAdapters.kt](../app/src/main/java/com/silverbp/android/sync/LanSyncAdapters.kt) | 所有 LAN 來源與接收端強制走授權協定 |
| [app/src/main/java/com/silverbp/android/sync/PeerSyncRunner.kt](../app/src/main/java/com/silverbp/android/sync/PeerSyncRunner.kt) | 背景同步綁定已驗證的配對對象 |
| [app/src/main/java/com/silverbp/android/ui/capture/CaptureScreen.kt](../app/src/main/java/com/silverbp/android/ui/capture/CaptureScreen.kt) | 拍攝入口顯示量測前休息提醒 |
| [app/src/main/java/com/silverbp/android/ui/care/FamilyCareScreen.kt](../app/src/main/java/com/silverbp/android/ui/care/FamilyCareScreen.kt) | 新增／接受／撤銷、唯讀預覽及分享 UI |
| [app/src/main/java/com/silverbp/android/ui/care/FamilyCareViewModel.kt](../app/src/main/java/com/silverbp/android/ui/care/FamilyCareViewModel.kt) | 分享畫面狀態、期限更新、匯出與錯誤處理 |
| [app/src/main/java/com/silverbp/android/ui/confirm/ConfirmReadingScreen.kt](../app/src/main/java/com/silverbp/android/ui/confirm/ConfirmReadingScreen.kt) | 前筆／差值／間隔不足提示與重測操作 |
| [app/src/main/java/com/silverbp/android/ui/confirm/ConfirmReadingViewModel.kt](../app/src/main/java/com/silverbp/android/ui/confirm/ConfirmReadingViewModel.kt) | 品質比較、重測草稿重置與無效數值守衛 |
| [app/src/main/java/com/silverbp/android/ui/nav/AppNavHost.kt](../app/src/main/java/com/silverbp/android/ui/nav/AppNavHost.kt) | 家庭分享設定入口與導航 |
| [app/src/main/java/com/silverbp/android/ui/nav/Destinations.kt](../app/src/main/java/com/silverbp/android/ui/nav/Destinations.kt) | 家庭分享設定入口與導航 |
| [app/src/main/java/com/silverbp/android/ui/report/VisitSummaryScreen.kt](../app/src/main/java/com/silverbp/android/ui/report/VisitSummaryScreen.kt) | PDF 與文字分享、非同步產生及失敗提示 |
| [app/src/main/java/com/silverbp/android/ui/report/VisitSummaryViewModel.kt](../app/src/main/java/com/silverbp/android/ui/report/VisitSummaryViewModel.kt) | 未知／封存成員停止載入，避免誤用本人資料 |
| [app/src/main/java/com/silverbp/android/ui/settings/SettingsScreen.kt](../app/src/main/java/com/silverbp/android/ui/settings/SettingsScreen.kt) | 家庭分享設定入口與導航 |
| [app/src/main/java/com/silverbp/android/ui/sync/PairingScreen.kt](../app/src/main/java/com/silverbp/android/ui/sync/PairingScreen.kt) | 配對完成引導使用者管理家庭分享授權 |
| [app/src/main/java/com/silverbp/android/ui/sync/PairingViewModel.kt](../app/src/main/java/com/silverbp/android/ui/sync/PairingViewModel.kt) | 首次同步授權閘道；取消配對撤銷授權 |
| [app/src/main/res/values-zh-rTW/strings_family_care.xml](../app/src/main/res/values-zh-rTW/strings_family_care.xml) | 中英家庭授權、配對、PDF／品質提示文案 |
| [app/src/main/res/values-zh-rTW/strings_i18n_pairing.xml](../app/src/main/res/values-zh-rTW/strings_i18n_pairing.xml) | 中英家庭授權、配對、PDF／品質提示文案 |
| [app/src/main/res/values-zh-rTW/strings_visit_summary.xml](../app/src/main/res/values-zh-rTW/strings_visit_summary.xml) | 中英家庭授權、配對、PDF／品質提示文案 |
| [app/src/main/res/values/strings_family_care.xml](../app/src/main/res/values/strings_family_care.xml) | 中英家庭授權、配對、PDF／品質提示文案 |
| [app/src/main/res/values/strings_i18n_pairing.xml](../app/src/main/res/values/strings_i18n_pairing.xml) | 中英家庭授權、配對、PDF／品質提示文案 |
| [app/src/main/res/values/strings_visit_summary.xml](../app/src/main/res/values/strings_visit_summary.xml) | 中英家庭授權、配對、PDF／品質提示文案 |
| [app/src/test/java/com/silverbp/android/core/MeasurementQualityTest.kt](../app/src/test/java/com/silverbp/android/core/MeasurementQualityTest.kt) | 差值、時間邊界、條件、危急與略過提醒單元測試 |
| [app/src/test/java/com/silverbp/android/reporting/VisitSummaryTest.kt](../app/src/test/java/com/silverbp/android/reporting/VisitSummaryTest.kt) | 摘要成員／期間／分期與長文字單元測試 |
| [notes/family-care-sharing.md](../notes/family-care-sharing.md) | 設計、操作流程、限制、驗證結果與檔案清單 |
| [sync/src/main/java/com/silverbp/android/sync/care/CareEnvelope.kt](../sync/src/main/java/com/silverbp/android/sync/care/CareEnvelope.kt) | 邀請／接受／快照／撤銷 envelope 及每授權加密 |
| [sync/src/main/java/com/silverbp/android/sync/care/CareGrant.kt](../sync/src/main/java/com/silverbp/android/sync/care/CareGrant.kt) | 跨模組授權模型、種類與欄位過濾政策 |
| [sync/src/main/java/com/silverbp/android/sync/engine/SyncRecord.kt](../sync/src/main/java/com/silverbp/android/sync/engine/SyncRecord.kt) | CARE_SHARE tag 26 註冊 |
| [sync/src/test/java/com/silverbp/android/sync/care/CareCipherTest.kt](../sync/src/test/java/com/silverbp/android/sync/care/CareCipherTest.kt) | 金鑰隔離、認證、nonce 與範圍／序號竄改單元測試 |
| [sync/src/test/java/com/silverbp/android/sync/care/CarePolicyTest.kt](../sync/src/test/java/com/silverbp/android/sync/care/CarePolicyTest.kt) | 授權範圍、欄位、期限與無效授權單元測試 |
