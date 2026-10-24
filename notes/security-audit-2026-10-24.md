# SilverBP Android 資安稽核與修補報告

日期：2026-10-24。範圍：`app`、`:sync`、`:cli`（`tools/cli`）、manifest/resources、Gradle version catalog、release/R8，以及相關測試。

## 結果與驗證邊界

已直接修正下列可確認的程式問題，並補上回歸測試；**未 commit、未 push、未執行 Gradle、未從沙箱下載相依套件**。未發現可由本次證據確認的 Critical；High 主要涉及未授權資料修改、授權繼承、PHI 外洩與金鑰／資料遺失。嚴重度依本專案實際可達條件，不把所有相依 CVSS 或理論 API 誤用直接列成 app 的 Critical。

本機已有 Kotlin／Android／JUnit 快取，因此完成離線編譯與測試；此結果**不等於完整 Android APK/AAB、Room KSP、manifest merge 或 release R8 成功**。升級後的 SQLCipher／Guava artifact 不在快取，尚未做新 artifact 編譯／native 遷移驗證。漏洞版本另以外部唯讀瀏覽工具核對官方資料，未向外傳送 repo 內容、PHI 或 key；詳見相依章節。

下表位置是修補後的檔案行，可在 diff 找到對應原始程式。改動檔案欄未加前綴的 app 路徑，均相對於 `app/src/main/java/com/silverbp/android/`；`sync` 模組明確標註。附錄列出所有改動檔案。

## 已修正問題

| ID | 嚴重度 | 位置（檔案:行） | 問題／前提 | 修法 | 改動檔案與測試 |
|---|---|---|---|---|---|
| AUD-01 | **High** | `app/src/main/java/com/silverbp/android/MainActivity.kt:31` | exported MainActivity 原本信任外部 Intent extras；其他 app 可偽造「已服藥」寫入、停止運動或任意內部導向，且在 App Lock 前執行。 | exported launcher 不處理特權 extras。immutable notification PendingIntent 改送 non-exported NotificationActivity；處理完以不含 extras 的 Intent 回 launcher，避免重複 NavHost。補時間／ID 上限。 | MainActivity.kt、新 NotificationActivity.kt、coach/{CoachNotifier,MedicationActionReceiver}.kt、exercise/ExerciseNotification.kt、AndroidManifest.xml；MedicationMarkTakenTest、PlatformSecurityPolicyTest。 |
| AUD-02 | **High** | `app/src/main/java/com/silverbp/android/ui/SilverBpApp.kt:35`；`app/src/main/java/com/silverbp/android/security/LockManager.kt:29` | 裝置驗證不可用時自動關閉 App Lock 並解密 DB；初始 locked=false 亦可能短暫露出畫面，opaque overlay 下的 NavHost／dialog／無障礙內容仍存在。 | 驗證失敗保持鎖定，不自動解密；初始 fail closed，設定未載入即 FLAG_SECURE；鎖定時不建立健康資料 NavHost。 | ui/SilverBpApp.kt、security/LockManager.kt；LockManagerTest。 |
| AUD-03 | **High** | `app/src/main/java/com/silverbp/android/security/DbKeyStore.kt:68`；`app/src/main/java/com/silverbp/android/core/db/SilverBpDatabase.kt:155` | SQLCipher key／encrypted marker 忽略 commit(false)，併發建立不同 key，或對既有密文 DB 補造新 key，可能造成永久健康資料遺失。 | 全域同步建立、檢查 key 長度與提交結果（含提交失敗後記憶體已變動重試）；既有密文只能使用已存在的 key；marker 與檔頭不符即拒絕。恢復碼也同步可靠持久化。 | security/DbKeyStore.kt、core/db/SilverBpDatabase.kt、backup/RecoveryCodeStore.kt；DbKeyStoreTest。 |
| AUD-04 | **High** | `app/src/main/java/com/silverbp/android/security/DbCipherMigration.kt:36` | 解密 export 在 swap journal 建立前中止會留下明文 .mig；清理／marker 失敗與 swap 時背景重開 DB 可能留存明文或破壞復原狀態。 | 清除 orphan migration-owned staging/sidecar；移轉全程由世代 gate 拒絕新工作、排空交易／cursor 後關閉 native helper；依 commit 階段復原，檢查清理、保留需要的 journal；保留復原可能用到的 wrapped key。 | security/DbCipherMigration.kt、core/db/DatabaseGate.kt、GuardedOpenHelperFactory.kt；DbCipherMigrationTest、DatabaseGateTest、GuardedOpenHelperFactoryTest。程式缺口已收尾；native／實機壓力驗證仍待完成。 |
| AUD-05 | **Medium** | `app/src/main/java/com/silverbp/android/security/KeystoreStringCipher.kt:36`；`app/src/main/java/com/silverbp/android/backup/BackupCrypto.kt:230` | 同 alias 首次建立缺少同步，多協程可能覆寫彼此的 Keystore key，導致 settings 或 backup wrap 永久不可解密。 | 序列化 get-or-create；解密時 key 缺失不得生成替代 key。更正未實際請求 StrongBox 的註解。 | security/KeystoreStringCipher.kt、backup/BackupCrypto.kt；硬體／首次啟動競態需實機。 |
| AUD-06 | **High** | `app/src/main/java/com/silverbp/android/reporting/PdfReportRenderer.kt:67` | 同日期期間的 PDF 使用固定檔名；下一位成員報表覆寫檔案後，持有舊 URI grant 的接收 app 可讀到未曾分享的新 PHI。 | 每次原子建立 UUID 檔名，渲染失敗刪除部分輸出並關閉 PdfDocument；PDF／Care JSON 共用 helper。 | reporting/{PdfReportRenderer,VisitSummaryPdf,ReportFiles}.kt、ui/care/FamilyCareViewModel.kt；ReportFilesTest。 |
| AUD-07 | **Medium** | `app/src/main/java/com/silverbp/android/reporting/ShareFileProvider.kt:11`；`app/src/main/java/com/silverbp/android/reporting/ReportFiles.kt:8` | 明文 PDF／JSON 暫存與既有 URI 讀取權限無到期限制。原 FileProvider XML 已限 cache/reports，未發現根目錄外洩設定。 | 僅允許 canonical reports 直接子檔案與 r 模式；一小時後拒絕新的 open；產生前、啟動及 app process 持續運作時每十五分鐘清理；統一 ClipData + READ grant，過期分享顯示訊息。 | 新 reporting/{ReportFiles,ShareFileProvider}.kt、reporting/ShareFile.kt、sharing/SharePdf.kt、SilverBpApplication.kt、AndroidManifest.xml、兩語 security_strings.xml；ReportFilesTest、PlatformSecurityPolicyTest。 |
| AUD-08 | **High** | `app/src/main/java/com/silverbp/android/sync/ChatSyncMappers.kt:134`；`app/src/main/java/com/silverbp/android/core/PrivateImageFiles.kt:33` | 特製且有效加密的 owner backup 可寫入任意聊天 imagePath；刪聊天可刪除 DB／key prefs 等私有檔案，雲端聊天也可能讀取其他可解碼私人圖片。photoFilename 可含 traversal。此項需要使用者匯入備份，非匿名 LAN 任意寫入。 | 圖片本不隨備份搬移，chat imagePath 不匯入／匯出；舊 DB 資料、append、讀取及刪除均限定 cache/chat-images/UUID.jpg，拒絕 symlink。照片限制 files/photos 合法相對路徑與每層 canonical 檢查。 | 新 core/PrivateImageFiles.kt、chat/ChatRepository.kt、di/ServiceLocator.kt、sync/{ChatSyncMappers,BpReadingSyncMapper,GlucoseReadingSyncMapper,WeightReadingSyncMapper,FoodLogSyncMapper}.kt、相關 nutrition/capture/machine UI；PrivateImageFilesTest、ChatImageBoundaryTest、BpReadingSyncMapperTest。 |
| AUD-09 | **Medium** | `app/src/main/java/com/silverbp/android/chat/ChatRepository.kt:140`；`app/src/main/java/com/silverbp/android/core/db/ChatDao.kt:67` | 刪除訊息或清空聊天只刪 DB 列，PHI 圖片仍留在 cache；舊 session 刪除又可能刪掉其他訊息共用圖片。 | 所有刪除路徑在刪列後清除合法且不再被引用的圖片；append/delete 用 Mutex 序列化；新增兩個查詢，不變更 schema。 | chat/ChatRepository.kt、core/db/ChatDao.kt；ChatImageBoundaryTest。 |
| AUD-10 | **Medium** | `sync/src/main/java/com/silverbp/android/sync/transport/Cbor.kt:115`；`app/src/main/java/com/silverbp/android/backup/BackupContainer.kt:117`；`app/src/main/java/com/silverbp/android/core/network/ResponseLimits.kt:7` | 備份/provider/Drive 先無界 readBytes 再驗上限；CBOR 宣告長度、深巢狀、Int 截斷、duplicate key／尾端資料可耗盡資源或造成歧義；雲端 JSON／SSE 亦無讀取上限。 | 分配前驗長度與剩餘 bytes，CBOR 深度32、最多100k項／16MiB文件、嚴格 UTF-8／有限數值；protocol records 有上限。備份串流讀取即限制既有128MiB payload與容器開銷，防整數溢位、新 schema 拒絕。雲端回應／SSE限2MiB且關閉 response。 | sync transport/{Cbor,SyncRecordCodec}.kt、protocol/ProtocolCodec.kt、app backup/{BoundedInput,BackupContainer,BackupCodec,BackupManager}.kt、GoogleDriveBackupClient.kt、新 core/network/ResponseLimits.kt、兩個 Gemini recognizer 檔；CborSecurityTest、BoundedInputTest、BackupCodecTest、ResponseLimitsTest。 |
| AUD-11 | **Medium** | `app/src/main/java/com/silverbp/android/backup/SilverBpBackupAgent.kt:24`；`app/src/main/res/xml/data_extraction_rules.xml:4` | 系統備份排除與 restore 僅依部分檔名黑名單，舊／OEM 還原仍可帶回照片、checkpoint 或新敏感設定。 | 系統 restore 消耗所有項目但不寫入；XML 對 root/file/database/sharedpref/external/device_* 全域排除。保留使用者明確執行的加密 .sbpbk 備份。 | backup/SilverBpBackupAgent.kt、res/xml/{backup_rules,data_extraction_rules}.xml；BackupPolicyTest。 |
| AUD-12 | **Medium** | `app/src/main/java/com/silverbp/android/recognition/GeminiCloudRecognizer.kt:91`；`app/src/main/java/com/silverbp/android/ui/capture/CaptureFlowViewModel.kt:69`；`tools/cli/src/main/kotlin/com/silverbp/cli/Main.kt:76` | 辨識回應／數值、sleep 明細、PK、照片 URI、例外訊息／stack trace 進 logcat；CLI 預設輸出健康數字、原始文字與影像路徑。例外亦可能攜帶服務 response body／SQL。 | app debug/release 均移除原始內容、ID、Throwable 與敏感動態訊息；保留事件及非識別整體統計。CLI 預設不輸出 PHI，--show-phi 明確 opt-in；清終端控制字元及截限長度。release R8 額外移除 v/d/i。 | recognition、capture、confirm、coach、health、sync、backup 等日誌呼叫（完整清單見附錄）；app/proguard-rules.pro；CLI Main.kt、新 CliArgs.kt；CliArgsTest、GoogleDriveBackupClientTest。 |
| AUD-13 | **High** | `sync/src/main/java/com/silverbp/android/sync/pairing/KeyStore.kt:84` | 不可信 deviceId 直接作為與本機 static private/public key、nodeId 共用的 preferences key；對端完成配對後可用保留名稱覆寫本機身分。 | peer key 隔離 __peer. namespace；所有公開 peer API 驗證 identifier 與32-byte key；內部 reader 不對外；相容正常舊 key 遷移；持久化失敗與損壞身分 fail closed。 | sync pairing/{KeyStore,PeerIdentity,QrPairing,PairingService}.kt；EncryptedPairingKeyStoreTest、QrPairingPayloadTest。 |
| AUD-14 | **High** | `sync/src/main/java/com/silverbp/android/sync/pairing/PairingService.kt:164`；`app/src/main/java/com/silverbp/android/care/CareGrantRepository.kt:261` | 同 deviceId 的新公鑰重配可繼承既有 accepted CareGrant；舊 session source/sink 僅綁 ID，未再次檢查已驗證 key。 | 拒絕無撤權的 pinned key 替換；forget 原子撤銷及清快照；重配保留 revoked tombstone。每次收送比對 session 已驗證公鑰、DB及安全 key store；每次 export 重新檢查 scope/owner/expiry。 | sync PairingService.kt、app care/{CareGrantRepository,CareGrantStore}.kt、sync/{LanSyncAdapters,PeerSyncRunner}.kt、ui/sync/PairingViewModel.kt；PairingServiceTest、PeerCareSyncIntegrationTest、更新 Android CareGrantRepositoryTest。 |
| AUD-15 | **Medium** | `sync/src/main/java/com/silverbp/android/sync/transport/FrameChannel.kt:77`；`sync/src/main/java/com/silverbp/android/sync/transport/NsdDiscovery.kt:180`；`app/src/main/java/com/silverbp/android/ui/sync/PairingViewModel.kt:32` | 阻塞 socket 不受 coroutine timeout 終止；未認證 LAN 連線／滴流輸入可占用工作執行緒。取消 SAS、離開畫面及背景 sync 亦有 socket 未關閉路徑。 | 可取消 IO 在取消時關閉 streams；accept/read 25秒、握手／initial round 30秒總期限、connect失敗關 socket；所有成功／失敗／取消路徑釋放；NSD去重集合最多256。 | sync transport/{FrameChannel,NsdDiscovery}.kt、pairing/PairingService.kt、app ui/sync/PairingViewModel.kt、sync/PeerSyncRunner.kt；FrameChannelSecurityTest。 |
| AUD-16 | **Medium** | `sync/src/main/java/com/silverbp/android/sync/engine/Hlc.kt:115`；`sync/src/main/java/com/silverbp/android/sync/protocol/SyncSession.kt:105` | 已認證 peer 可送極遠未來 HLC，污染持久水位／時鐘並影響後續更新；logical65535導致後續 tick失敗。 | 整批寫入前與 observe 都拒絕超前本機超過5分鐘的 HLC；logical overflow進位1ms；hex格式嚴格。 | sync engine/Hlc.kt、protocol/SyncSession.kt、app care/CareGrantRepository.kt；HlcTest。 |
| AUD-17 | **Medium** | `app/src/main/java/com/silverbp/android/care/CareGrantRepository.kt:76`；`app/src/main/java/com/silverbp/android/care/CareDataSource.kt:40`；`sync/src/main/java/com/silverbp/android/sync/care/CareEnvelope.kt:27` | 已配對 peer 可無限持久化未接受 Offer／Revoke；單授權查詢和整輪 snapshot 沒有配置預算。 | 每 peer含撤銷歷史最多256 grants，單輪4,000,000 bytes；SQL先LIMIT剩餘額度+1；10k records、2MiB明文與欄位長度上限，超額拒絕而非靜默截斷；Base64前驗長度，解密後驗 scope與完整投影。 | app care/{CareGrantRepository,CareDataSource}.kt、sync care/{CareGrant,CareEnvelope}.kt；CarePolicyTest、PeerCareSyncIntegrationTest。 |
| AUD-18 | **Medium** | `app/src/main/java/com/silverbp/android/settings/UserSettingsRepository.kt:463`；`app/src/main/java/com/silverbp/android/settings/UserSettingsRepository.kt:524` | 備份設定可改 app_lock_enabled，tombstone 可刪任何既存設定（含裝置安全／帳號／entitlement），超出 portable setting 權限；token數與非有限 sleep target 未約束。 | 新增 portable key allowlist，更新及刪除皆強制；App Lock及timeout不匯出／匯入；本機setter與還原token範圍512..8192，拒絕非有限 sleep值。 | settings/UserSettingsRepository.kt、新 PortableSettingsPolicy.kt；PortableSettingsPolicyTest。 |
| AUD-19 | **Low** | `app/src/main/java/com/silverbp/android/backup/auto/GoogleDriveBackupClient.kt:199` | Drive fileId直接拼入 URL，可注入 path/query/fragment，使請求指向非預期資源。 | ID限1–256 ASCII字母數字／_-，使用 addPathSegment；錯誤body不傳入例外。 | backup/auto/GoogleDriveBackupClient.kt；GoogleDriveBackupClientTest。 |

## 已確認安全邊界及額外補強

- **Noise／重放**：原本正常握手之後的 AEAD nonce 已能拒絕重放；沒有證據支持「原本所有同步可被重放」的說法。新增完整握手後才能 split、同一握手僅 split 一次、當次 SAS 確認後才能 initial sync、取消後不得確認、nonce失敗後禁用、每方向 mutex。這些屬 **Low 防誤用補強**，以 NoiseXkTest／PairingServiceTest 覆蓋。三訊息 Noise XK、HKDF/X25519/ChaCha20-Poly1305 與 wire version 沒有另造新密碼協定。
- **CareGrant**：LAN source/sink 僅處理 CARE_SHARE，拒絕經 LAN 寫 clinical tables／settings；完整 immutable scope、來源／接收裝置、成員、資料種類、時間窗、expiry、accepted 狀態與 sequence 都在資料邊界驗證，不只在 UI。碰撞本機 memberId 仍只進 care snapshot，不能覆寫該成員臨床列。撤權、換 key、重新配對、舊 session、偽造 scope、未知 clinical record 有整合測試。
- **TLS／cleartext**：未發現 trust-all TrustManager、關閉 hostname verification、WebView SSL bypass 或 app HTTP 明文端點。原 `usesCleartextTraffic=false` 已存在；新增明確 `network_security_config.xml`，只信任 system CA，不信任 user-installed CA，不設 debug override。這是 **Low policy 補強**，不是將 Android 33+ 原有安全預設誤報為漏洞。Noise LAN raw TCP 由 Noise 加密，HTTP cleartext policy 不能取代其認證。
- **API key redirect**：Gemini 使用 `x-goog-api-key` 自訂 header；OkHttp 的預設跨 origin redirect 防護不會自動移除此自訂 header。因此五個辨識 client 與 chat（含注入 client）禁用 redirect／HTTPS→HTTP redirect。列為 **Low 條件式憑證防護**：需可信 API 回覆 redirect 才觸發，未觀察到現行 Google API 實際惡意 redirect。位置：`recognition/GeminiCloudRecognizer.kt:41`、`recognition/chat/GeminiCloudChatRecognizer.kt:58`。
- **source／BuildConfig key**：掃描 tracked text 的 Google/AWS/GitHub/private-key 等 credential pattern，未找到實際 credential-shaped literal。`BuildConfig` 沒有 Gemini/Hugging Face secret；Gemini BYOK與 HF token 使用 Keystore 包裝。Maps API key從未追蹤的 local.properties進 manifest；這是可被擷取的 Android client key，必須在 Google Cloud限制 package／release簽章／API，不能依靠R8保密，console限制無法在 repo 驗證。
- **exported／intent／deep link**：launcher與Health Connect rationale保留必要 exported；permission-usage alias有平台permission，service／receiver／provider為非exported。沒有公開 app URI deep-link filter。QR僅由配對流程消費，新增duplicate／unknown query、userinfo／port／path／fragment及長度驗證；QR內長期公鑰不是secret。通知使用immutable PendingIntent。
- **WebView**：三模組未使用 WebView、JavaScript bridge、file-URL access 或 SSL error proceed；沒有可修補的 WebView入口。
- **備份密碼學**：沿用隨機 DEK、AES-256-GCM、Argon2id恢復碼 KEK與既有KDF成本限制；驗證nonce/tag/wrap/header，拒絕 payload manifest 宣告較新版 DB schema；未將 header／manifest schema 一致性與 schemaVersion=0 列為已驗證保證。系統備份全部排除，SAF／Drive明確匯出的加密備份仍可用。
- **release／R8**：既有release minify＋resource shrink＋optimize規則保留，顯式 `isDebuggable=false`；新增strip Log.v/d/i。沒有新增 `-dontobfuscate`、`-dontshrink` 或關閉驗證。SQLCipher JNI／Room／serialization keep保留以避免破壞功能；現有第三方廣泛keep/dontwarn不視為獨立漏洞，必須用正式release smoke test確認。檔案：`app/build.gradle.kts:73`、`app/proguard-rules.pro:15`。

## 相依套件／已知 CVE

這是版本與可達性稽核，**不是完整 SCA／SBOM 證明**；無Gradle resolution，不能宣稱所有transitive或native元件沒有CVE，也不能只因套件版本舊就編造漏洞。

| 套件／來源 | 發現與嚴重度 | 處置與限制 |
|---|---|---|
| `net.zetetic:sqlcipher-android`，catalog原4.6.1 | **Low（本app可達性；上游記憶體漏洞本身較高）**。4.6.1基於SQLite3.46.1，落在CVE-2025-29087／3277（concat_ws）、CVE-2025-6965（SQL aggregate）、CVE-2025-7709（FTS5 index）的舊版本範圍。repo未找到讓攻擊者執行任意SQL或匯入原始SQLite／FTS5檔的入口。 | catalog升至**4.10.0／SQLite3.50.4**，修復這批已確認2025問題，保留同族Java API與DB格式。新native庫不在快取，須下載後實機測移轉。這不是「已無任何CVE」的承諾；2026 FTS5問題另列殘餘事項。官方對照：[SQLCipher changelog](https://github.com/sqlcipher/sqlcipher/blob/master/CHANGELOG.md)、[SQLite CVE狀態](https://sqlite.org/cves.html)。 |
| `com.google.guava:guava`，快取可見31.1-android（catalog原無直接版本） | **Low（本app可達性）**。舊版本涵蓋CVE-2023-2976暫存檔問題，以及官方33.7.2修正的CVE-2026-102554反序列化過度配置；未發現repo直接使用FileBackedOutputStream或Java ObjectInputStream觸發這些路徑。快取檔案不等於所有variant的最終resolved graph。 | catalog新增**33.7.2-android**，app加入minimum dependency constraint，僅存在該相依時提升版本；不是force降級更高版本。新artifact未下載，正式build要用dependencyInsight確認。官方：[32.0.0 release](https://github.com/google/guava/releases/tag/v32.0.0)、[33.7.2 release](https://github.com/google/guava/releases/tag/v33.7.2)。 |
| OkHttp4.12.0／Okio傳遞相依 | 未找到可證實該宣告版本命中的已知漏洞；舊OkHttp低於4.9.2、舊Okio低於3.4.0的已知問題不能直接套用到本版本。 | 不盲升5.x；修正本app自訂key redirect策略與回應資源上限。正式resolved版本仍需SCA。 |
| Tink Android1.8.0／security-crypto1.1.0-alpha07 | Tink CVE-2020-8929的舊版範圍不涵蓋1.8.0；官方列出的C++ JSON解析漏洞也不能直接套到Java Android。alpha／deprecated本身不等於CVE。 | 無把握的API重大升級不執行。既有X25519與Keystore API不改；仍應盤點打包後Gson／protobuf等傳遞相依與平台provider。[Tink已知問題](https://developers.google.com/tink/known-issues)、[Tink release notes](https://github.com/tink-crypto/tink/releases)。 |
| 其餘catalog：AGP9.2.1、Kotlin2.2.10、KSP2.3.2、Compose BOM2026.02.01、Room2.7.0、DataStore1.1.1、CameraX1.4.0、WorkManager2.10.0、LiteRT-LM0.11.0、MediaPipe0.10.26.1、MLKit、HealthConnect1.1.0、Coil2.7.0、Argon2kt1.6.0、Maps／osmdroid6.1.20、Google auth／Billing8.3.0等 | 已檢閱宣告；沒有足夠證據把特定CVE確定套用至其實際Android／native artifact及可達程式路徑。 | 未做投機升級，列入可連網環境的完整SCA及native SBOM。JUnit4.13.2與測試用org.json20240303亦非本次已知舊漏洞版本。 |

版本修改：`gradle/libs.versions.toml:23`、`:38`、`:122`及`app/build.gradle.kts:130`。若新artifact在後續建置無法下載，應修復下載／鏡像環境；不要默默回退到舊有漏洞版本並宣稱已修。

## 驗證結果

- **638個JUnit測試通過，100個測試類別**，涵蓋app／sync的全部目前`*Test.kt` JVM測試及CLI參數測試。第一輪失敗來自手動harness先編譯了較早FrameChannel版本以及cwd不符合app測試預期，重新編譯並修正cwd後完整通過；沒有刪除失敗測試來取得綠燈。
- 直接執行快取 **Kotlin2.2.10 K2JVMCompiler**，app與sync全部production Kotlin及全部JVM測試來源編譯成功，使用serialization／Compose plugin；非Gradle。編譯時用快取依賴、Android36 API與從resource symbol table／新XML產生的compile-only R。不能替代Gradle dependency resolution、Room KSP或Android resource link。
- CLI完整Main／CliArgs／共享BP prompt/parser來源以JVM21編譯成功，對照快取LiteRT Android0.11.0公開API（無Android SDK classpath）；**精確litertlm-jvm與桌面JNI未驗證**。CLI sourceSet改明確JVM檔案allowlist，避免原本把Android recognizer誤編進CLI。
- Android `aapt2 compile --dir app/src/main/res`通過；82個XML解析通過。ChatDao新增兩條SQL在schema23建立的SQLite記憶體DB驗證成功，未改表schema。app全部instrumentation測試原始碼離線編譯通過；沒有實機執行。
- `git diff --check`通過；tracked text credential-pattern掃描未找到實際key literal。沒有執行Gradle、APK安裝、R8、實機網路、滲透掃描或native inference。
- 本機驗證紀錄：`/tmp/silverbp-security-check/{sync,app,sync-test,app-test,cli-test,android-test}.log`、`tests-final.log`（`OK (638 tests)`）、`resources.zip`；CLI API編譯紀錄`/tmp/silverbp-cli-security-check/compile.log`。這些是本沙箱暫存佐證，不是納入repo的交付檔。

## 未修正項目／殘餘風險與原因

| 項目 | 嚴重度／狀態 | 原因與後續 |
|---|---|---|
| DB加密仍為opt-in，私人照片／chat-images／部分checkpoint不受SQLCipher涵蓋 | **Medium，設計殘餘風險** | 本次修正key管理、fail closed、路徑及清理，沒有冒充「所有PHI已做application-layer encryption」。目前依Android FBE／app sandbox保護；若要求即使完整私有檔案被離線擷取也不可讀，仍需強制DB移轉、照片加密格式、Coil／相機／模型讀取adapter及復原流程。無實機及完整build無法安全驗證這種資料格式全面遷移，因此未在本修補任意改動。 |
| SQLCipher後續2026問題／整體SCA | **Low，未證實本app可利用** | 官方列CVE-2026-11822／11824涉及可執行任意SQL、FTS5及disabled defensive等前提；本app沒找到觸發入口。此次採有把握的4.10.0，並未宣稱涵蓋3.53.2之後修補。更大native升級、所有transitive／ABI打包版本、OpenSSL／ML native CVE須可下載環境與裝置驗證。 |
| Hardware-backed／StrongBox、key使用需不需要使用者驗證 | **設計／裝置依賴** | Keystore可能為TEE、StrongBox或其他支援；未強制StrongBox。資料key刻意非每次user-auth綁定，讓背景備份／照護／提醒可運作；App Lock是UI gate。若威脅模型要求每次讀PHI都驗證，須重新設計背景功能；目前不得宣稱抵抗root／同process任意程式碼執行。 |
| 分享撤權與安全抹除 | **平台限制** | 到期可阻止後續open並刪暫存，但已開FD、接收app複製、使用者SAF匯出不能追回；flash刪檔也非可證明安全覆寫。Care遠端離線時只能在重連得知撤權，已合法取得的內容無法強制消失。 |
| 大量合法資料與時鐘 | **功能／可用性限制** | 10k／2MiB snapshot、4MB round、256含revoked grants為拒絕策略，尚無paging／tombstone GC協定；超額須縮小授權範圍。超過5分鐘clock skew會拒絕sync，需校準裝置時間。128MiB備份上限仍可能在低RAM裝置造成記憶體壓力，後續可改串流容器。 |
| Maps key雲端限制、第三方SDK/native內部log、通知鎖屏行為 | **外部設定／未驗證** | Repo不能驗證Google Cloud key限制或保證native SDK不記log。用藥通知既有「已服藥」action仍可按使用者鎖屏通知設定操作，沒有增加每次biometric要求；若產品要求鎖屏不得寫用藥，需將action設authenticationRequired並實機驗證。 |
| 完整APK/AAB、Room KSP、release R8與新依賴 | **未執行驗證** | 使用者指定沙箱無網路／無法跑Gradle；現有快取手動編譯成功只能證實目前來源API／語法和JVM行為，不能聲稱新artifact或完整Android release可建置。後續建置檢查列於下一節。 |

## 必須實機／可建置環境驗證

1. **建置**：下載新增版本後執行`:app:testDebugUnitTest :sync:testDebugUnitTest :cli:test`、`:app:assembleDebug :app:assembleRelease :cli:installDist`（release需既有簽章／Maps設定），產生Room KSP、新DAO與merged manifest，檢查release non-debuggable、R8 JNI／serializer、dependencyInsight實際Guava與SQLCipher版本。另跑Android instrumentation。
2. **未授權Intent**：用另一app／shell直接啟動MainActivity加medication／stop／route extras，應無寫入／停止；直接啟動NotificationActivity應遭Permission Denial。實際通知tap／action仍正常，暖／冷啟動、Back、App Lock、process recreation不建立兩個NavHost或重複寫入。
3. **App Lock／Keystore**：無憑證、biometric lockout、移除／重設憑證、OTA、重開機、設定未載入、accessibility、彈窗與recents截圖；保持gate且不得自動解密。缺憑證需到Android Settings重新設定後重試。測硬體backing及commit失敗／磁碟滿／重試。
4. **SQLCipher移轉**：encrypt/decrypt每一snapshot/export/journal/rename/marker/cleanup階段kill，驗DB/WAL一致與無明文.mig/.bak殘留；有背景worker與舊DAO／長交易時壓力測試；使用4.10.0 native庫確認既有4.6.1資料可開、migration鏈與ABI／page size相容。
5. **分享與圖片**：不同成員同期間匯出不覆寫；provider只讀、canonical traversal（含encoded slash／symlink）拒絕；1h後新open失敗、程序運作時15min清理及重啟清理、失敗輸出刪除。檢查照片、聊天attachment、刪除／共用引用、到期提示兩語。已開FD副本不列撤回成功。
6. **備份**：真SAF provider、Drive、v1/v2舊檔／錯碼／惡意header／超大stream／未知schema；Android33–36/OEM cloud與D2D、舊dataset restore不得帶回app資料。低RAM大備份另測。
7. **同步**：兩台Android及Android↔iOS Noise/SAS／QR、不同key同ID、忘記重配、scope偽造、member碰撞、未接受／已撤銷／過期、record replay／亂序、時鐘偏移、大量grants、NSD衝突與網路切換；drip-feed／突然斷線／取消／離開後確認socket及worker真正結束。
8. **TLS／雲端／CLI**：MITM測userCA與cleartext拒絕、跨origin302不送API key、正常Gemini JSON／SSE與模型下載仍可用；CLI用實際Java21／litertlm-jvm／模型／圖片smoke test，確認預設不列PHI，`--show-phi`輸出明確且終端控制碼已移除。

## 改動檔案完整清單

以下清單包含程式、設定、單元／instrumentation測試；純日誌去敏亦列入，避免漏報。`notes/security-audit-2026-10-24.md`為本報告。

```text
app/build.gradle.kts
app/proguard-rules.pro
app/src/androidTest/java/com/silverbp/android/care/CareGrantRepositoryTest.kt
app/src/main/AndroidManifest.xml
app/src/main/java/com/silverbp/android/MainActivity.kt
app/src/main/java/com/silverbp/android/NotificationActivity.kt
app/src/main/java/com/silverbp/android/SilverBpApplication.kt
app/src/main/java/com/silverbp/android/achievements/AchievementStore.kt
app/src/main/java/com/silverbp/android/achievements/StepSyncWorker.kt
app/src/main/java/com/silverbp/android/backup/BackupCodec.kt
app/src/main/java/com/silverbp/android/backup/BackupContainer.kt
app/src/main/java/com/silverbp/android/backup/BackupCrypto.kt
app/src/main/java/com/silverbp/android/backup/BackupManager.kt
app/src/main/java/com/silverbp/android/backup/BoundedInput.kt
app/src/main/java/com/silverbp/android/backup/RecoveryCodeStore.kt
app/src/main/java/com/silverbp/android/backup/SilverBpBackupAgent.kt
app/src/main/java/com/silverbp/android/backup/auto/AutoBackupWorker.kt
app/src/main/java/com/silverbp/android/backup/auto/GoogleAuthClient.kt
app/src/main/java/com/silverbp/android/backup/auto/GoogleDriveBackupClient.kt
app/src/main/java/com/silverbp/android/billing/BillingClientWrapper.kt
app/src/main/java/com/silverbp/android/billing/EntitlementRevalidationWorker.kt
app/src/main/java/com/silverbp/android/care/CareDataSource.kt
app/src/main/java/com/silverbp/android/care/CareGrantRepository.kt
app/src/main/java/com/silverbp/android/care/CareGrantStore.kt
app/src/main/java/com/silverbp/android/chat/ChatRepository.kt
app/src/main/java/com/silverbp/android/coach/BpAnomalyWatcher.kt
app/src/main/java/com/silverbp/android/coach/CoachNotifier.kt
app/src/main/java/com/silverbp/android/coach/DailyReminderWorker.kt
app/src/main/java/com/silverbp/android/coach/MedicationActionReceiver.kt
app/src/main/java/com/silverbp/android/coach/MedicationReminderWorker.kt
app/src/main/java/com/silverbp/android/coach/NutritionBackfillWorker.kt
app/src/main/java/com/silverbp/android/coach/SleepBackfillWorker.kt
app/src/main/java/com/silverbp/android/coach/WeeklyReportWorker.kt
app/src/main/java/com/silverbp/android/core/PrivateImageFiles.kt
app/src/main/java/com/silverbp/android/core/db/ChatDao.kt
app/src/main/java/com/silverbp/android/core/db/SilverBpDatabase.kt
app/src/main/java/com/silverbp/android/core/network/ResponseLimits.kt
app/src/main/java/com/silverbp/android/di/ServiceLocator.kt
app/src/main/java/com/silverbp/android/exercise/ExerciseNotification.kt
app/src/main/java/com/silverbp/android/exercise/HealthConnectExerciseBridge.kt
app/src/main/java/com/silverbp/android/exercise/SessionCheckpointStore.kt
app/src/main/java/com/silverbp/android/health/BpSyncWorker.kt
app/src/main/java/com/silverbp/android/health/ExerciseSyncWorker.kt
app/src/main/java/com/silverbp/android/health/GlucoseSyncWorker.kt
app/src/main/java/com/silverbp/android/health/HealthConnectBpBridge.kt
app/src/main/java/com/silverbp/android/health/HealthConnectBridge.kt
app/src/main/java/com/silverbp/android/health/HealthConnectGlucoseBridge.kt
app/src/main/java/com/silverbp/android/health/HealthConnectNutritionBridge.kt
app/src/main/java/com/silverbp/android/health/HealthConnectWeightBridge.kt
app/src/main/java/com/silverbp/android/health/WeightSyncWorker.kt
app/src/main/java/com/silverbp/android/recognition/AICoreBpService.kt
app/src/main/java/com/silverbp/android/recognition/DeviceCapabilities.kt
app/src/main/java/com/silverbp/android/recognition/GeminiCloudRecognizer.kt
app/src/main/java/com/silverbp/android/recognition/GemmaBpService.kt
app/src/main/java/com/silverbp/android/recognition/ImagePreprocess.kt
app/src/main/java/com/silverbp/android/recognition/ModelBootstrap.kt
app/src/main/java/com/silverbp/android/recognition/ModelDownloadWorker.kt
app/src/main/java/com/silverbp/android/recognition/chat/AICoreChatService.kt
app/src/main/java/com/silverbp/android/recognition/chat/GeminiCloudChatRecognizer.kt
app/src/main/java/com/silverbp/android/recognition/chat/GemmaChatService.kt
app/src/main/java/com/silverbp/android/reporting/PdfReportRenderer.kt
app/src/main/java/com/silverbp/android/reporting/ReportFiles.kt
app/src/main/java/com/silverbp/android/reporting/ShareFile.kt
app/src/main/java/com/silverbp/android/reporting/ShareFileProvider.kt
app/src/main/java/com/silverbp/android/reporting/VisitSummaryPdf.kt
app/src/main/java/com/silverbp/android/security/DbCipherMigration.kt
app/src/main/java/com/silverbp/android/security/DbKeyStore.kt
app/src/main/java/com/silverbp/android/security/KeystoreStringCipher.kt
app/src/main/java/com/silverbp/android/security/LockManager.kt
app/src/main/java/com/silverbp/android/settings/PortableSettingsPolicy.kt
app/src/main/java/com/silverbp/android/settings/UserSettingsRepository.kt
app/src/main/java/com/silverbp/android/sharing/SharePdf.kt
app/src/main/java/com/silverbp/android/sync/BpReadingSyncMapper.kt
app/src/main/java/com/silverbp/android/sync/ChatSyncMappers.kt
app/src/main/java/com/silverbp/android/sync/FoodLogSyncMapper.kt
app/src/main/java/com/silverbp/android/sync/GlucoseReadingSyncMapper.kt
app/src/main/java/com/silverbp/android/sync/LanSyncAdapters.kt
app/src/main/java/com/silverbp/android/sync/LanSyncWorker.kt
app/src/main/java/com/silverbp/android/sync/PeerSyncRunner.kt
app/src/main/java/com/silverbp/android/sync/RoomSyncAdapters.kt
app/src/main/java/com/silverbp/android/sync/WeightReadingSyncMapper.kt
app/src/main/java/com/silverbp/android/ui/SilverBpApp.kt
app/src/main/java/com/silverbp/android/ui/backup/BackupViewModel.kt
app/src/main/java/com/silverbp/android/ui/capture/CaptureFlowViewModel.kt
app/src/main/java/com/silverbp/android/ui/capture/CaptureScreen.kt
app/src/main/java/com/silverbp/android/ui/capture/GlucoseCaptureScreen.kt
app/src/main/java/com/silverbp/android/ui/capture/GlucoseCaptureViewModel.kt
app/src/main/java/com/silverbp/android/ui/capture/WeightCaptureScreen.kt
app/src/main/java/com/silverbp/android/ui/capture/WeightCaptureViewModel.kt
app/src/main/java/com/silverbp/android/ui/care/FamilyCareViewModel.kt
app/src/main/java/com/silverbp/android/ui/chat/ChatScreen.kt
app/src/main/java/com/silverbp/android/ui/coach/CoachViewModel.kt
app/src/main/java/com/silverbp/android/ui/confirm/ConfirmGlucoseViewModel.kt
app/src/main/java/com/silverbp/android/ui/confirm/ConfirmReadingViewModel.kt
app/src/main/java/com/silverbp/android/ui/exercise/machine/MachineCaptureScreen.kt
app/src/main/java/com/silverbp/android/ui/exercise/machine/MachineWorkoutDraftHolder.kt
app/src/main/java/com/silverbp/android/ui/nutrition/BarcodeScanScreen.kt
app/src/main/java/com/silverbp/android/ui/nutrition/NutritionConfirmScreen.kt
app/src/main/java/com/silverbp/android/ui/nutrition/NutritionScreen.kt
app/src/main/java/com/silverbp/android/ui/nutrition/NutritionViewModel.kt
app/src/main/java/com/silverbp/android/ui/report/ReportViewModel.kt
app/src/main/java/com/silverbp/android/ui/sync/PairingViewModel.kt
app/src/main/res/values-zh-rTW/security_strings.xml
app/src/main/res/values/security_strings.xml
app/src/main/res/xml/backup_rules.xml
app/src/main/res/xml/data_extraction_rules.xml
app/src/main/res/xml/network_security_config.xml
app/src/test/java/com/silverbp/android/backup/BackupCodecTest.kt
app/src/test/java/com/silverbp/android/backup/BackupPolicyTest.kt
app/src/test/java/com/silverbp/android/backup/BoundedInputTest.kt
app/src/test/java/com/silverbp/android/backup/auto/GoogleDriveBackupClientTest.kt
app/src/test/java/com/silverbp/android/chat/ChatImageBoundaryTest.kt
app/src/test/java/com/silverbp/android/coach/MedicationMarkTakenTest.kt
app/src/test/java/com/silverbp/android/core/PrivateImageFilesTest.kt
app/src/test/java/com/silverbp/android/core/network/ResponseLimitsTest.kt
app/src/test/java/com/silverbp/android/reporting/ReportFilesTest.kt
app/src/test/java/com/silverbp/android/security/DbCipherMigrationTest.kt
app/src/test/java/com/silverbp/android/security/DbKeyStoreTest.kt
app/src/test/java/com/silverbp/android/security/LockManagerTest.kt
app/src/test/java/com/silverbp/android/security/PlatformSecurityPolicyTest.kt
app/src/test/java/com/silverbp/android/settings/PortableSettingsPolicyTest.kt
app/src/test/java/com/silverbp/android/sync/BpReadingSyncMapperTest.kt
app/src/test/java/com/silverbp/android/sync/PeerCareSyncIntegrationTest.kt
gradle/libs.versions.toml
sync/src/main/java/com/silverbp/android/sync/care/CareEnvelope.kt
sync/src/main/java/com/silverbp/android/sync/care/CareGrant.kt
sync/src/main/java/com/silverbp/android/sync/engine/Hlc.kt
sync/src/main/java/com/silverbp/android/sync/pairing/KeyStore.kt
sync/src/main/java/com/silverbp/android/sync/pairing/PairingService.kt
sync/src/main/java/com/silverbp/android/sync/pairing/PeerIdentity.kt
sync/src/main/java/com/silverbp/android/sync/pairing/QrPairing.kt
sync/src/main/java/com/silverbp/android/sync/protocol/ProtocolCodec.kt
sync/src/main/java/com/silverbp/android/sync/protocol/SyncSession.kt
sync/src/main/java/com/silverbp/android/sync/transport/Cbor.kt
sync/src/main/java/com/silverbp/android/sync/transport/FrameChannel.kt
sync/src/main/java/com/silverbp/android/sync/transport/NoiseTransport.kt
sync/src/main/java/com/silverbp/android/sync/transport/NoiseXk.kt
sync/src/main/java/com/silverbp/android/sync/transport/NsdDiscovery.kt
sync/src/main/java/com/silverbp/android/sync/transport/SyncRecordCodec.kt
sync/src/test/java/com/silverbp/android/sync/care/CarePolicyTest.kt
sync/src/test/java/com/silverbp/android/sync/engine/HlcTest.kt
sync/src/test/java/com/silverbp/android/sync/pairing/EncryptedPairingKeyStoreTest.kt
sync/src/test/java/com/silverbp/android/sync/pairing/PairingServiceTest.kt
sync/src/test/java/com/silverbp/android/sync/pairing/QrPairingPayloadTest.kt
sync/src/test/java/com/silverbp/android/sync/transport/CborSecurityTest.kt
sync/src/test/java/com/silverbp/android/sync/transport/FrameChannelSecurityTest.kt
sync/src/test/java/com/silverbp/android/sync/transport/NoiseXkTest.kt
tools/cli/build.gradle.kts
tools/cli/src/main/kotlin/com/silverbp/cli/CliArgs.kt
tools/cli/src/main/kotlin/com/silverbp/cli/Main.kt
tools/cli/src/test/kotlin/com/silverbp/cli/CliArgsTest.kt
notes/security-audit-2026-10-24.md
```

## 第二輪複查

日期：2026-10-24。範圍仍為 `app`、`:sync`、`:cli`。先逐項核對八個 High，再檢查其他項目、修補新增的邊界及回歸測試。未執行 Gradle、未連網下載或查詢、未 commit／push；沒有外觀性修改或新相依版本調整。上方保留第一輪紀錄，以下是第二輪結論。

**判定（含 R2-10 收尾）：12 項完整、7 項不完整（已補修），無剩餘「有疑慮」項目。**「完整」表示檢閱的程式入口與離線測試未找到原問題的可行繞過，不代表完整 APK／native／裝置行為已驗證。AUD-04 的檔案復原與舊 Room 參照／交易競態均已補修；本次設計與驗證界線見文末 R2-10 收尾。

### 19 項逐項判定

| ID | 判定 | 複查證據、繞過檢查及處置 |
|---|---|---|
| AUD-01（High） | **完整** | `MainActivity.onCreate/onNewIntent` 只有實際 `NotificationActivity` 才消費特權 extras；exported launcher 無此路徑。通知目標為 non-exported component，PendingIntent immutable；receiver 非 exported，dose ID／時間驗證仍存在。核對 `MedicationMarkTakenTest`、`PlatformSecurityPolicyTest`；跨 app 真實 Intent／recents 重送仍須裝置測試。 |
| AUD-02（High） | **完整** | `LockManager` 初始 locked=true；設定未載入不建立健康 NavHost 並設 FLAG_SECURE，驗證失敗不關閉鎖也不解密；只有成功 callback 解鎖。未找到 rationale activity 或備份設定可繞 gate。`LockManagerTest` 通過；硬體 lockout／accessibility 仍須實機驗證。 |
| AUD-03（High） | **不完整（已補修）** | 原有 key 建立同步、長度及 commit(false) 處理正確；但 swap recovery 可在確認密文金鑰存在之前清除唯一可救資料的 staging。現先 `requirePassphrase`，marker 成功後才清 `.mig/.bak`；缺 key 不補造且保留復原檔。補 `DbKeyStoreTest` 缺 key 保留 plaintext export／backup 測試。 |
| AUD-04（High） | **完整（R2-10 已補修）** | 保留 durable SWAP／RESTORE／FINALIZE journal、fsync、舊 journal 相容性及缺 main／key 時拒絕建立空 DB。此次以共用 SQLite helper 世代 gate 封住已快取 DAO、statement、raw cursor 與 transaction；migration 先拒絕新工作，排空後同步 close，再執行 recovery／export／swap。DB 相依 DI 快取於下次取得時重建；舊參照維持失效。JVM 並發與 wrapper 測試通過，native／實機項目仍列於文末。 |
| AUD-06（High） | **完整** | `PdfReportRenderer`、`VisitSummaryPdf`、Care JSON 均經 `ReportFiles.create` 原子建立 UUID 檔，沒有重用舊 URI 對應檔案；渲染失敗清理仍在。`ReportFilesTest` 通過，未找到舊 grant 讀到下一次匯出的路徑。 |
| AUD-08（High） | **完整** | Chat mapper 的本機 imagePath 匯出／匯入皆為 null；舊 DB 投影、append、雲端讀圖及刪除都經 `PrivateImageFiles`。照片四個 mapper 驗證相對名稱，實際存取逐層拒絕 symlink／traversal。`PrivateImageFilesTest`、`ChatImageBoundaryTest`、`BpReadingSyncMapperTest` 通過；同 process 任意程式執行不在此路徑防護保證內。 |
| AUD-13（High） | **不完整（已補修）** | peer namespace、保留 ID、32-byte key 與 private/public 對應驗證完整；但 failed commit 後同程序會再信任未落盤 cached identity，且原鎖只限 instance。新增共用鎖及 failed preferences commit 重試，成功前不提供身分；正常讀不額外寫盤。`EncryptedPairingKeyStoreTest` 覆蓋 static/node/peer/forget、跨 wrapper、cached 與 durable map 分離。此新增缺口評為 Medium，並非 namespace 再次繞過。 |
| AUD-14（High） | **完整** | 核對 Noise/QR pin、session authenticated key、DB key、key store 三方比對；forget transaction 撤權清 snapshot，重配保留 revoked tombstone，每次 export 再驗 owner/scope/expiry。HELLO 的 deviceId 不作授權依據；未見同 ID 換 key 或舊 session 繼承授權。`PairingServiceTest`、`PeerCareSyncIntegrationTest` 通過。 |
| AUD-05 | **完整** | `KeystoreStringCipher` 與 `BackupCrypto` 為單例，同步 get-or-create；decrypt 缺 key 不生成替代 key。manifest 無另設多 process。實際 Keystore／首次建立競態仍須實機。 |
| AUD-07 | **完整** | provider 非 exported，open 僅接受 r、reports 的 canonical 直接子檔及兩個 URI segments；1h 後拒絕新 open，產生前／啟動／15min 清理仍接線。既有 FD、外部副本及 app 停止期間無主動清理是平台／生命週期限制。 |
| AUD-09 | **不完整（已補修）** | backup 的 mapper 直接寫 DAO，tombstone、message overwrite、session REPLACE 的 CASCADE 及整表 Replace 原本跳過清圖；取消亦可漏掉刪圖。現在同一 `ChatRepository` mutex 包住整個 Room restore transaction，commit／rollback 後重查引用，finally 與 NonCancellable 清理；本機三種 delete 同樣處理取消。補真實 Job 取消、共用引用、rollback、CASCADE 與 Replace 測試。 |
| AUD-10 | **不完整（已補修）** | CBOR 通用界線成立，但 BackupCodec 手動 map parser 漏 duplicate／trailing，block 在限制前先複製、總 record 無額度；Drive 三支 JSON 與 OFF 回應無界，SSE 的 CRLF 少計 byte。現補嚴格解析、16MiB block 複製前驗證、100k records、版本及 header/manifest 一致性、JSON 2MiB 與 SSE 原始 UTF-8/CRLF byte 預算。現行 manifest v1/v2 都保留；新增各路徑回歸。 |
| AUD-11 | **完整** | BackupAgent 的 full/KV/file restore 不寫資料；cloud/D2D XML 對九個 storage domains 全域排除。`BackupPolicyTest` 通過；OEM 實際 restore 仍須裝置驗證。 |
| AUD-12 | **不完整（已補修）** | app/sync 日誌未再找到 PHI、ID、動態例外或 stack trace；但 CLI Engine／檔案 I/O 的未捕捉 Exception 仍可把影像路徑或模型內容送 stderr。新增最外層 `cliExitCode`，只輸出固定錯誤及 exit 1，保留原參數錯誤／辨識失敗 exit 2 行為；`CliExecutionTest` 驗證 message、cause、stack trace 不外洩。第三方 native 自行輸出仍未保證。 |
| AUD-15 | **完整** | 核對阻塞 stream 取消時關閉、socket accept/read 25s、握手／initial round 30s、connect 失敗及 SAS/VM 取消清理；NSD 去重有上限。`FrameChannelSecurityTest` 通過；兩機／NSD callback／網路切換仍須實機。 |
| AUD-16 | **不完整（已補修）** | LAN 在首筆 apply 前已驗整批 HLC，overflow 進位與 hex 格式亦正確；但 backup Merge 是先 sink.apply 才 observe，後者拒絕未來時間卻留下已寫入列。現整批 validateRemote 通過才允許 restore transaction、撤權或清表；新增未來 HLC 在首／末位置皆不執行 callback、不推進時鐘的測試。 |
| AUD-17 | **不完整（已補修）** | grants／records／單 snapshot 上限成立，但 4,000,000-byte round budget 原本只有送端執行，惡意 peer 可突破至 transport 上限。收端現在首筆 apply 前加總 CARE_SHARE envelope UTF-8 bytes，與送端共用常數；真 Noise 測試以字元數小於 4MB、實際 bytes 超限的兩份 envelope 驗證整輪拒絕且 DB/watermark 不變。 |
| AUD-18 | **完整** | 匯入與 tombstone 都先查 portable allowlist，snapshot 不含 App Lock；無安全／帳號／entitlement 任意刪鍵入口。token 本機 setter、讀取及匯入限 512..8192，sleep setter／restore 拒絕非有限值。`PortableSettingsPolicyTest` 通過。 |
| AUD-19 | **完整** | Drive download/delete 共用 `fileUrl`，ID 僅 1–256 ASCII 字母數字／_-，再 addPathSegment；例外不含錯誤 body。`GoogleDriveBackupClientTest` 通過。另發現 OFF 同類問題，列 R2-09，未把 Drive 已修項目誤判為仍可繞過。 |

### 新發現／殘留缺口與修法

下表的 app 程式位置相對於 `app/src/main/java/com/silverbp/android/`；sync／CLI 明列模組。位置以函式為準，避免後續編輯使行號失準。

| ID | 嚴重度 | 位置與可達條件 | 修法、修改檔案及測試 |
|---|---|---|---|
| R2-01 | **High** | `security/DbCipherMigration.kt` 的 rollback/reconcile：copy 中途失敗會留下半份 main，舊存在性判斷視為完成並刪唯一完整 backup。 | append+fsync journal 區分 RESTORE／FINALIZE；snapshot／restore bytes fsync；cleanup 前記錄完成狀態，失敗保留可重試資料。同檔、`DbCipherMigrationTest`；instrumented decrypt 保留 key 的過時斷言亦修正。 |
| R2-02 | **High** | `DbCipherMigration.reconcileSwapOnStartup` 清 staging 前未驗 key；`core/db/SilverBpDatabase.build` 在 main 尚缺且 key store 失敗時可當新安裝建立空 DB。 | 密文先 requirePassphrase，ROLL_BACK 延後刪 `.mig` 至 marker 持久化後；pending journal/staging 不可當空安裝。修改上述兩檔；`DbKeyStoreTest` 與 `DbCipherMigrationTest` 覆蓋唯一 plaintext export、backup 保留及 marker 失敗重試。 |
| R2-03 | **Medium** | `sync/.../pairing/KeyStore.kt`：commit(false) 後 cached identity／刪除結果被使用，跨 instance 首次建立缺共用鎖。 | 共用鎖、保留 failed prefs 並先完成持久化重試；正常讀取不增加 commit。`EncryptedPairingKeyStoreTest` 模擬已改記憶體、未落盤及跨 wrapper 重試。 |
| R2-04 | **Medium** | `backup/BackupCodec.kt` 的 header/manifest/decodePayload；`backup/auto/GoogleDriveBackupClient.kt` JSON；`nutrition/OpenFoodFactsClient.kt`；chat SSE 回應。 | 嚴格 map／尾資料、版本/schema/chat metadata 一致性，100k record 及複製前 block 上限；HTTP 共用 2MiB helper，SSE 正確計 CRLF。修改上述檔、`core/network/ResponseLimits.kt`、`recognition/chat/GeminiCloudChatRecognizer.kt`、BackupManager 接線；補 `BackupCodecTest`、`GoogleDriveBackupClientTest`、`OpenFoodFactsSecurityTest`、`ResponseLimitsTest`。 |
| R2-05 | **Medium** | `backup/BackupManager.import` 的 DAO restore 繞過 `chat/ChatRepository` 圖片清理；取消後也可能只刪列不刪檔。 | 共用 mutex 包住 transaction，commit／rollback 後在 finally 重查引用並清理；`ChatRepository.kt`、`BackupManager.kt`、`di/BackupModule.kt`、`ChatImageBoundaryTest`。不在 transaction 內先刪檔，避免 rollback 丟失仍需圖片。 |
| R2-06 | **Medium** | `BackupManager.import` Merge 模式：有效加密 owner backup 的超未來 HLC 可先持久化，再被 observe 拒絕。 | 整批 HLC preflight 後才允許 restore mutation；`BackupManager.kt`、新增 `BackupRestoreValidationTest.kt`。此入口需使用者匯入備份，非匿名 LAN 寫入。 |
| R2-07 | **Medium** | `sync/.../protocol/SyncSession.run` 只依賴 sender 的 care round 大小限制，惡意已認證 peer 不受此約束。 | 首筆寫入前驗整輪 envelope UTF-8 bytes；`SyncSession.kt`、`sync/.../care/CareGrant.kt`、`care/CareGrantRepository.kt` 共用常數；`PeerCareSyncIntegrationTest` 驗整輪拒絕。 |
| R2-08 | **Medium** | `tools/cli/.../Main.kt` Engine／檔案錯誤未捕捉，可將 PHI 路徑、模型輸出或 cause 印至 stderr。 | 外層固定錯誤輸出，保留退出碼；`Main.kt`、新增 `CliExecution.kt`／`CliExecutionTest.kt`。 |
| R2-09 | **Low** | OFF barcode scanner 含 CODE_128，rawValue 可帶 path/query；`OpenFoodFactsClient.lookup` 原本直接插入網址。未發現憑證外洩或任意 host SSRF 證據。 | client 邊界限 8–14 位 ASCII 數字，addPathSegment／addQueryParameter 組 URL，無效值不發請求；`OpenFoodFactsClient.kt`、`OpenFoodFactsSecurityTest.kt`。 |
| R2-10 | **High，已修正** | 原 singleton reset／getter 鎖無法隔離已快取的 Room、DAO、repository、CareGrantStore、worker、同步與備份參照，亦未排空 native 交易／cursor。 | 新增 `DatabaseGate`（世代、入場 lease、排空 barrier）與 `GuardedOpenHelperFactory`，plain／cipher、Room callback、compiled statement 與 cursor 均經 gate。`withGatedTransaction` 將完整 suspend 交易呼叫納入 lease；`resetForMigration(block)` 排空後同步關 helper，涵蓋 recovery／export／swap。`ServiceLocator`／modules 採 `generationLazy`，交易／backup factory 固定同代依賴；舊 handle 拒絕，新 lookup 重建。新增兩組 JVM 測試，詳見文末。 |

### 本輪驗證與剩餘事項

**675 個 JUnit 測試通過（103 個類別，比第一輪增加 37 個測試）**，涵蓋 app／sync 全部目前 `*Test.kt` 及 CLI 測試。直接使用快取 Kotlin 2.2.10 compiler、serialization／Compose plugin，app／sync 全部 production Kotlin、全部 JVM 測試與全部 Android instrumentation 測試來源編譯成功；CLI 完整 Main／helper／共享 parser 以 JVM21 target、快取 LiteRT Android 0.11.0 公開 API 編譯成功。最終來源時間亦核對沒有落在對應編譯開始之後；`git diff --check` 通過。

驗證使用現有快取、Android36 API 及 compile-only R，不使用 Gradle dependency resolution／Room KSP／resource link；SQLCipher／Guava 新 artifact、精確桌面 `litertlm-jvm`／JNI、實際 APK/R8 與 instrumentation 執行仍未驗證。**來源離線可編譯，不等於完整 Android 發行建置成功。** 本輪沒有重查第一輪的外部 CVE／版本資料，不能把第一輪資料當成第二輪完整 SCA 結論。

本機佐證：`/tmp/silverbp-security-round2/{sync,app,sync-test,app-test,cli-test,android-test}.log`、`tests-final.log`（`OK (675 tests)`）；CLI：`/tmp/silverbp-cli-security-round2/compile.log`。R2-10 快取 bytecode 檢閱保存在 `/tmp/storage-{RoomDatabase,WithTransaction,SupportSQLiteConnectionPool,SQLCipherPool}.txt`。這些暫存檔未納入 repo，並非裝置實測證明。

- **AUD-04/R2-10 程式缺口已收尾**：世代 gate、排空及 DI 重建已接入並通過 JVM 測試；仍須持有舊 DAO、長交易、活躍 Flow／cursor 及背景 worker 的 native 並發壓力驗證（詳見文末）。
- 仍須在可建置環境完成 APK/AAB、Room KSP、manifest merge、R8、native ABI／SQLCipher 遷移及 Android instrumentation。新增 JVM fake DAO 的 commit/rollback/CASCADE 測試不等於實際 Room 執行。
- journal 與檔案 fsync 測試涵蓋程序中斷後的檔案狀態；完整斷電、目錄 metadata durability、Keystore 失效與磁碟滿仍須實機。硬體驗證／通知 Intent／分享 grant／NSD 網路切換同第一輪待驗。
- 128MiB 備份、100k records、care 4MB／10k／256 grants 都是拒絕式上限；尚無分頁或串流重設，合法超大資料與低 RAM 裝置可能需要後續設計。未知 wire record 被 decoder 跳過的水位相容性問題仍保留，未觀察到授權繞過，未在此輪改協定。
- 圖片刪除與引用更新不是跨檔案系統原子交易，process kill／刪檔失敗仍可能留 cache；已開 FD／外部副本不能追回。DB 加密仍 opt-in，照片未全面 application-layer encryption，App Lock 仍為 UI gate；原設計風險沒有因本輪修補消失。

### 本輪修改檔案

```text
app/src/androidTest/java/com/silverbp/android/security/DbCipherMigrationInstrumentedTest.kt
app/src/main/java/com/silverbp/android/backup/BackupCodec.kt
app/src/main/java/com/silverbp/android/backup/BackupManager.kt
app/src/main/java/com/silverbp/android/backup/auto/GoogleDriveBackupClient.kt
app/src/main/java/com/silverbp/android/care/CareGrantRepository.kt
app/src/main/java/com/silverbp/android/chat/ChatRepository.kt
app/src/main/java/com/silverbp/android/core/db/SilverBpDatabase.kt
app/src/main/java/com/silverbp/android/core/network/ResponseLimits.kt
app/src/main/java/com/silverbp/android/di/BackupModule.kt
app/src/main/java/com/silverbp/android/nutrition/OpenFoodFactsClient.kt
app/src/main/java/com/silverbp/android/recognition/chat/GeminiCloudChatRecognizer.kt
app/src/main/java/com/silverbp/android/security/DbCipherMigration.kt
app/src/test/java/com/silverbp/android/backup/BackupCodecTest.kt
app/src/test/java/com/silverbp/android/backup/BackupRestoreValidationTest.kt
app/src/test/java/com/silverbp/android/backup/auto/GoogleDriveBackupClientTest.kt
app/src/test/java/com/silverbp/android/chat/ChatImageBoundaryTest.kt
app/src/test/java/com/silverbp/android/core/network/ResponseLimitsTest.kt
app/src/test/java/com/silverbp/android/nutrition/OpenFoodFactsSecurityTest.kt
app/src/test/java/com/silverbp/android/security/DbCipherMigrationTest.kt
app/src/test/java/com/silverbp/android/security/DbKeyStoreTest.kt
app/src/test/java/com/silverbp/android/sync/PeerCareSyncIntegrationTest.kt
notes/security-audit-2026-10-24.md
sync/src/main/java/com/silverbp/android/sync/care/CareGrant.kt
sync/src/main/java/com/silverbp/android/sync/pairing/KeyStore.kt
sync/src/main/java/com/silverbp/android/sync/protocol/SyncSession.kt
sync/src/test/java/com/silverbp/android/sync/pairing/EncryptedPairingKeyStoreTest.kt
tools/cli/src/main/kotlin/com/silverbp/cli/CliExecution.kt
tools/cli/src/main/kotlin/com/silverbp/cli/Main.kt
tools/cli/src/test/kotlin/com/silverbp/cli/CliExecutionTest.kt
```

## R2-10／AUD-04 收尾（2026-10-24）

**判定：R2-10 High 已修正，AUD-04 的已確認程式缺口完成收尾。** 保留前輪 journal／rollback 修補；本次不更動 schema、資料格式或加密演算法。

### 連線生命週期設計

- `DatabaseGate` 在 migration 開始即遞增世代並停止新工作入場；舊 DB／DAO／repository 的下一次資料庫操作拋出 `DatabaseUnavailableException`（CancellationException 子類，讓 Room 自有 invalidation coroutine 安全取消，避免未捕獲例外使 app 崩潰）。已入場的同步操作與既有交易可完成其同代巢狀操作；migration 等全部 lease 歸零，才執行 close／檔案操作。
- plain SQLite 與 SQLCipher 都經 `GuardedOpenHelperFactory`。helper 開啟、Room callback 留存的 DB、所有 database／statement 操作皆受控；cursor 不暴露底層物件，lease 持有至 close。Room Flow 只在每次實際查詢占 lease，不讓永續訂閱阻擋 migration。
- native begin/end transaction 連續持有 lease；`withGatedTransaction` 另以 coroutine context 傳遞完整呼叫的 lease，涵蓋 dispatcher 切換、Room 收尾及取消 rollback。ServiceLocator 注入交易、RoomCareGrantStore 與 BackupManager 全數接入；raw backup 清表及 care query 亦受 helper 邊界保護。
- `resetForMigration(block)` 先排空、同步關 native helper、關 Room，才執行 reconcile／snapshot／export／驗證／swap／rollback／cleanup。gate 覆蓋整段，不在 reset 後提前解鎖。helper close 成功後冪等；close 失敗不交換檔案，保留失效 singleton 並拒絕開第二個 pool，須重試 migration 或重新啟動。cursor close／native endTransaction 失敗則標記排空失敗，拒絕新工作及檔案交換直到 process 重啟，不能只減少 lease 就宣稱 native 已排空。
- ServiceLocator 與 Sync／Care／Backup modules 的 DB 相依 lazy 依世代重建。舊 manager／transaction 閉包固定同代依賴，不能把新 DAO 混入舊交易。KeyStore、同步時鐘、設定及 app scope 保持原生命週期；AchievementStore 每次工作取得當代 DAO，BpAnomalyWatcher 依完成世代重新訂閱，LAN worker 取得 DB 遇 gate 拒絕時要求 retry。

### 本次驗證與仍需實機項目

**本次 90 個相關 JUnit 測試（11 個類別）通過，含新增 19 項生命週期／並發測試。** 前節 675 項為前輪歷史結果，未把本次選測誤列為全套重跑。本機佐證：`/tmp/silverbp-r210/{app,app-test,android-test}.log`、`tests.log`；直接編譯／測試腳本為 `/tmp/silverbp-r210-compile.py`、`/tmp/silverbp-r210-tests.py`（暫存檔未納入 repo）。

- 新增 `DatabaseGateTest` 13 項及 `GuardedOpenHelperFactoryTest` 6 項：持有舊 DAO／repository／helper／statement／callback DB 時拒絕讀寫；長交易與 cursor 阻擋 swap；8 個背景工作並發；同代巢狀交易；migration 後新 handle 正常；suspend 跨 dispatcher、取消／中斷／失敗釋放與快取重建；native 釋放失敗不執行 swap，正常世代失效不觸發未捕獲 coroutine 例外。wrapper 測試直接測 production wrapper，native delegate 為 JVM fake。
- 已以本機快取 Kotlin 2.2.10、Android36 API 與依賴直接編譯 app 全部 production Kotlin、全部 JVM 測試及 Android instrumentation 測試來源；未使用 Gradle 或網路。此為來源／API 編譯檢查，不替代 Room KSP、resource link、manifest merge、R8 或 APK/AAB 建置。
- 仍須在真實 Room＋SQLCipher 執行加密／解密往返，讓 CareGrantStore／備份還原長交易、raw cursor、Flow、WorkManager 與同步同時運作；確認 native pool 已排空、舊 handle 拒絕、資料／row count／WAL 保持正確、新 lookup 可用。既有畫面的失效例外與重新取得流程也須裝置驗證。
- 仍須涵蓋程序 kill、磁碟滿、Keystore／marker／close 失敗，以及 journal／rename 的斷電 durability。gate 為單 process；manifest 目前未配置第二個 DB process，若日後加入需另設跨程序協調。未關閉的 cursor／永不結束的交易會持續阻止 migration，不能以 timeout 強行交換檔案。

### 本次改動檔案

```text
app/src/main/java/com/silverbp/android/achievements/AchievementStore.kt
app/src/main/java/com/silverbp/android/backup/BackupManager.kt
app/src/main/java/com/silverbp/android/care/CareGrantStore.kt
app/src/main/java/com/silverbp/android/coach/BpAnomalyWatcher.kt
app/src/main/java/com/silverbp/android/core/db/DatabaseGate.kt
app/src/main/java/com/silverbp/android/core/db/GuardedOpenHelperFactory.kt
app/src/main/java/com/silverbp/android/core/db/SilverBpDatabase.kt
app/src/main/java/com/silverbp/android/di/BackupModule.kt
app/src/main/java/com/silverbp/android/di/CareModule.kt
app/src/main/java/com/silverbp/android/di/ServiceLocator.kt
app/src/main/java/com/silverbp/android/di/SyncModule.kt
app/src/main/java/com/silverbp/android/security/DbCipherMigration.kt
app/src/main/java/com/silverbp/android/sync/LanSyncWorker.kt
app/src/test/java/com/silverbp/android/core/db/DatabaseGateTest.kt
app/src/test/java/com/silverbp/android/core/db/GuardedOpenHelperFactoryTest.kt
notes/security-audit-2026-10-24.md
```
