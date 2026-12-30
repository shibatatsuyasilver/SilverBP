# SilverBP — 上架發布指南(逐步操作版)

建置、簽章、上架 Google Play 的完整操作手冊。本文件不含任何機密 —
所有密鑰都放在 `local.properties`(已被 git 忽略)。

> 開發人員帳戶於 2026-06-11 註冊(2023-11-13 之後建立的個人帳戶),
> 因此**適用封閉測試規定**:至少 12 位測試者連續加入滿 14 天,
> 才能申請生產(正式)發布資格。Google 帳號本身的建立日期無關。

---

## 時間軸總覽

| 時間 | 要做的事 | 對應章節 |
|---|---|---|
| 第 0 天(今天) | 帳戶身分驗證、建立 app、提交健康聲明 + 前景服務聲明、建 Google Group 開始募測試者 | A、B、C-8、C-9、G |
| 第 0–3 天 | 填完 App content 全部表單、商店資訊、建 AAB 上內部測試自測 | C、D、E、F |
| 第 3–17 天 | 封閉測試 14 天:12+ 位測試者保持加入、跑冒煙清單、盯報告 | G、H、I |
| 第 17 天起 | 申請生產發布資格 → 通過後分階段發布 10%→50%→100% | J、K |
| 上線後 | 監控 Crashes & ANRs、處理 v1.1 清單 | L、M |

---

## A. 開發人員帳戶(已繳費,完成剩餘驗證)

1. 開 [play.google.com/console](https://play.google.com/console) 登入繳費用的 Google 帳號。
2. 左側若出現「**驗證身分**」橫幅:準備**政府核發證件**(護照/身分證)照片與
   **地址證明**,照畫面指示上傳。個人帳戶通常 1–3 天過。
3. Console 首頁 → 右上角設定(齒輪)→「開發人員帳戶」→「帳戶詳細資料」:
   確認開發人員名稱(會顯示在商店上,例如 `Silver`)、聯絡 email、電話已驗證。
4. 注意:身分驗證沒過之前不能發布任何軌道,先把這關清掉。

## B. 建立應用程式

1. Play Console 首頁 →「**建立應用程式**」。
2. 逐欄填:
   - 應用程式名稱:`SilverBP`(之後可改)
   - 預設語言:`中文(繁體)– zh-TW`
   - 應用程式或遊戲:**應用程式**
   - 免費或付費:**免費**(⚠️ 發布後不能改成付費)
3. 勾兩個聲明(開發人員計畫政策、美國出口法),按「建立應用程式」。

## C. App content(應用程式內容)— 全部表單逐項

路徑:左側選單最下方 →「**政策**」→「**應用程式內容**」。每一項點「開始」或「管理」。

### C-1. 隱私權政策

1. 先確認 GitHub repo → Settings → Pages 已啟用(Source: `main` / `/docs`)。
2. 瀏覽器開 `https://<你的帳號>.github.io/<repo>/privacy.html` 確認看得到。
3. 把這個 URL 貼進「隱私權政策網址」→ 儲存。

### C-2. 應用程式存取權(App access)

1. SilverBP 的核心功能**不需登入**(Google 登入可「稍後再說」跳過),
   選「**所有功能均可在沒有特殊存取權的情況下使用**」。
2. 但審查員若要測 Drive 備份需要 Google 帳號 — 保險作法:選「全部或部分功能受限」,
   新增一組說明:「Google 登入僅用於選用的雲端備份,可點『稍後再說』跳過;
   核心血壓/運動記錄功能無需帳號」。兩種擇一,前者較簡單。

### C-3. 廣告

- 「您的應用程式是否包含廣告?」→ **否**。

### C-4. 內容分級(IARC 問卷)

1. 輸入聯絡 email → 類別選「**公用程式、生產力、通訊或其他**」。
2. 問卷全部據實答 **否**(無暴力、無性、無毒品、無賭博、無粗話、
   無使用者生成內容、不分享位置給其他使用者、無數位商品購買)。
3. 送出後立刻拿到各區分級(普遍級/3+),按「儲存」。

### C-5. 目標對象與內容

1. 目標年齡層:勾 **18 歲以上**(健康管理工具;**不要**勾任何未成年,
   勾了會觸發家庭政策審查)。
2. 「應用程式是否會吸引兒童?」→ 否。

### C-6. 新聞應用程式 / COVID-19 / 政府應用程式 / 金融功能

- 全部選 **否**(金融功能:「我的應用程式不提供任何金融功能」)。

### C-7. 資料安全(Data Safety)— 逐頁操作

1. 「概覽」頁按「開始」。
2. **資料收集與安全性**:
   - 「是否收集或分享必要的使用者資料?」→ **是**
   - 「資料是否在傳輸過程中加密?」→ **是**(HTTPS/WSS/Noise XK/加密備份)
   - 「是否提供刪除資料的方式?」→ **是**(app 內可刪記錄、解除連結可刪雲端備份)
3. **資料類型**頁，發布前依實際資料流逐項核對收集與分享狀態。特別檢查使用者自選的雲端 AI 所接收的健康摘要、文字訊息、照片與通話音訊。

   | 類別 → 資料類型 | 收集 | 分享 | 必要或可選 | 備註 |
   |---|---|---|---|---|
   | 健康與健身 → 健康資訊 | ✓ | 需核對 | 必要(核心功能) | 血壓、血糖、體重、運動、睡眠、營養。另核對選用雲端 AI 時傳送的授權摘要，含 Grok Voice 通話選附的摘要 |
   | 位置 → 精確位置 | ✓ | ✗ | 可選(GPS 運動才用) | 僅裝置端 |
   | 相片和影片 → 相片 | ✓ | ✓* | 可選 | *依使用者選擇將辨識照片或聊天圖片傳給 Gemini、OpenAI 或 Anthropic，照片不會傳給 xAI |
   | 音訊檔案 → 語音或錄音 | 需核對 | 需核對 | 可選 | 僅限使用者自備 xAI 金鑰並主動發起的 AI 教練 Grok Voice 通話。核對即時串流的資料安全申報 |
   | 個人資訊 → 電子郵件地址 | ✓ | ✗ | 可選(Drive 備份才用) | 可跳過登入 |
   | 應用程式活動 → 其他動作 | ✓ | ✗ | 必要 | 用藥、飲食打卡等記錄 |

   - 聊天助理使用系統聽寫，僅傳送文字給 xAI。只有使用者以個人 xAI API 金鑰（BYOK）在「AI 教練」同意並主動發起 Grok Voice 通話時，SilverBP 才會透過 `wss://api.x.ai/v1/realtime` 將麥克風音訊即時串流至 xAI，並接收合成語音回覆。僅附上使用者為本次通話勾選並預覽的近 7 天唯讀血壓與訓練摘要，也可不附摘要。
4. 每種類型的「資料用途」勾「**應用程式功能**」即可,不勾廣告/分析。
5. 「資料是否由使用者主動提供或自動收集」:健康資料選兩者
   (手動輸入 + Health Connect 背景讀取)。
6. 預覽 → 提交。

### C-8. 健康應用程式聲明 ⚠️ 最優先,審核數天到數週

路徑:政策 → 應用程式內容 →「**健康應用程式**」→ 開始。

1. 「您的應用程式是否屬於健康應用程式?」→ **是**。
2. 功能類別:勾「**健康與健身**」(不要勾「醫療」— 會要求醫療器材認證)。
3. 目前 manifest 的健康/健身相關權限清單如下,表單依**活動 / 營養 / 睡眠 / 其他**
   分組,**逐欄填使用理由**(可直接用下面文字)。實測會要求填的是
   `ACTIVITY_RECOGNITION` 與所有 **READ** 類權限;`WRITE_*` 類通常不需另填說明
   (只有讀取敏感資料才要),但保留於此備查:
   - `ACTIVITY_RECOGNITION`(分組:活動):「存取裝置計步器,辨識使用者在 App 內
     進行走路/跑步運動時的活動量,用於運動追蹤與每日/每週運動目標進度。」
   - `READ_STEPS`(分組:活動):「讀取每日步數,用於步數目標獎章與連續達標統計。」
   - `READ_WEIGHT`(分組:其他/身體測量):「讀取 Health Connect 體重紀錄,匯入使用者的智慧體重計或其他健康 App 體重資料,用於體重趨勢與 BMI 計算。」
   - `READ_NUTRITION`(分組:營養):「讀取營養(鈉)資料,用於高血壓飲食教練的鈉攝取追蹤。」
   - `READ_SLEEP`(分組:睡眠):「讀取睡眠時數,用於生活教練的睡眠目標追蹤。」
   - `READ_HEALTH_DATA_IN_BACKGROUND`(分組:其他):「以排程工作在背景回補缺漏日的
     步數/睡眠/營養/體重,讓趨勢保持最新;資料僅在裝置端處理與儲存,絕不上傳開發者伺服器。」
   - `WRITE_BLOOD_PRESSURE`(若被要求):「使用者手動或拍照記錄的血壓值,經其同意鏡像寫入 Health Connect,供其他健康 app 共用。」
   - `WRITE_BLOOD_GLUCOSE`(若被要求):「使用者手動或拍照記錄的血糖值,經其同意鏡像寫入 Health Connect,供其他健康 app 共用。」
   - `WRITE_WEIGHT`(若被要求):「使用者手動或拍照記錄的體重值,經其同意鏡像寫入 Health Connect,供其他健康 app 共用。」
   - `WRITE_EXERCISE` / `WRITE_EXERCISE_ROUTE`(若被要求):「使用者主動開始的運動(走路/跑步)及其 GPS 路線,經同意寫入 Health Connect。」
   - `WRITE_NUTRITION`(若被要求):「使用者記錄的飲食(熱量、鈉等),經同意寫入 Health Connect。」
4. 隱私政策 URL 會被比對 — 我們的 `docs/privacy.html` 已含對應揭露,直接過。
5. 提交。狀態會顯示「審核中」;**通過前不能正式發布**(測試軌道通常可以)。

> 任何新增/移除 `android.permission.health.*` 權限都會讓既有健康應用程式聲明失效,
> 必須在本頁逐項更新並**重新提交**(審核同樣需數天到數週)。血糖與體重目前已是正式
> manifest 權限,不是 future-only 項目。

### C-9. 前景服務權限聲明 ⚠️ 需要影片

路徑:政策 → 應用程式內容 →「**前景服務權限**」(或在「敏感應用程式權限」內)。

1. **先錄影片**(30 秒,手機螢幕錄影即可):
   開 SilverBP → 運動頁 → 按「開始」→ 顯示前景通知與地圖軌跡 → 按「結束」。
2. 上傳 YouTube,權限設「**不公開**(unlisted)」,複製連結。
3. 表單中 `FOREGROUND_SERVICE_LOCATION` →
   - 用途說明:「使用者主動開始 GPS 運動(走路/跑步)時,前景服務持續記錄位置
     以繪製路線與計算距離;結束運動即停止。服務僅由使用者明確操作啟動。」
   - 影片連結:貼 YouTube URL。
4. 表單中 `FOREGROUND_SERVICE_DATA_SYNC` →
   - 用途說明:「使用者主動下載或更新裝置端 AI 模型時,WorkManager 前景服務顯示常駐進度通知並保持下載不中斷;下載完成或取消即停止。不會上傳健康資料。」
   - 影片連結:若 Console 要求,補一段從設定啟動模型下載並顯示下載通知的短影片。
5. 提交。

## D. 商店資訊(Store listing)

路徑:新版 Console 為「**監控及改善**」→「**商店資訊**」(舊版在「拓展使用者群 →
商店發佈資訊 → 主要商店發佈資訊」)。同一頁要填名稱/簡短/完整說明 + 圖示/主題圖/截圖。

1. **預設(zh-TW)**定稿文案(直接貼,已對齊 release build 真實功能、無療效宣稱):
   - 應用程式名稱(≤30 字):`SilverBP`
   - 簡短說明(45/80 字):
     `拍照記血壓、GPS 運動追蹤、用藥提醒與 AI 健康教練,專為長輩打造的血壓管理 App。`
   - 完整說明(≤4000 字):見下方「附錄五:商店文案定稿」。**禁用字眼:治療、診斷、醫療**
     (只可出現在結尾免責聲明)。
2. 「**新增翻譯**」→ `英文 (美國) – en-US` → 填英文三欄(見附錄五英文版)。
3. **圖像資源**(同頁下方;素材已產出於 `~/Downloads/`):
   - 應用程式圖示:`silverbp-icon-512.png`(512×512 PNG,≤1MB)— 由 adaptive icon
     前景 `silverbp_fg` 疊深藍漸層背景合成。
   - 主題圖片(Feature graphic):`silverbp-feature-1024x500.png`(1024×500 PNG,≤15MB)。
   - 手機螢幕截圖:**至少 2 張**(宣傳資格建議 4–8 張、每邊 ≥1080px:今日頁、拍血壓計、
     運動地圖、Coach 週報、趨勢圖),9:16、每邊 320–3840px。
     ⚠️ 運動地圖那張要用 **release 簽章版**(Maps key 綁 release SHA-1)才有圖。
   - **7 吋/10 吋平板截圖**:新版 Console 標 `*`(看似必填)。app 無平板版型,
     先只填手機截圖試存;若被擋,把手機截圖(9:16、≥1080px)直接也傳進平板欄位即可
     (尺寸符合規範)。Chromebook / Android XR 非必填,略過。
4. 儲存。

## E. 建置 AAB 並上傳「內部測試」

### E-1. 建置

```sh
# local.properties 需有 KEYSTORE_PATH / KEYSTORE_PASS / KEY_ALIAS / KEY_PASS / MAPS_API_KEY
./gradlew :app:testDebugUnitTest          # 測試全綠
./gradlew :app:bundleRelease              # 產出 AAB
# 產出:app/build/outputs/bundle/release/app-release.aab
```

`assembleRelease` / `bundleRelease` 會在缺少任一簽章值或 `MAPS_API_KEY` 時**直接失敗**,
避免產出 debug 簽章或空白 Maps key 的上架檔。

### E-2. 上傳到內部測試軌道

1. 左側「**測試與發布**」→「測試」→「**內部測試**」→「建立新版本」。
2. 第一次會問 **Play 應用程式簽署**:選「使用 Google 產生的金鑰」(預設)→ 繼續。
   你的 keystore 從此是「上傳金鑰」,Google 持有「應用程式簽署金鑰」。
3. 拖入 `app-release.aab` → 版本名稱自動帶 `1 (1.0)` → 填版本資訊(發布備註,
   zh-TW 隨意寫「首個內部測試版」)→「下一步」→「儲存並發布」。
4. 「**測試人員**」分頁 → 建立 email 名單(先放自己 + 家人 2–3 個)→ 儲存
   →「**複製連結**」把加入連結傳給自己 → 手機點開 → 「成為測試人員」→ 從 Play 商店安裝。
5. 自己先跑一輪第 I 節的冒煙清單。

## F. Maps API key 補 App signing SHA-1(第一次上傳後立刻做)

1. Play Console → 左側「**測試與發布**」→「設定」→「**應用程式簽署**」
   (Setup → App integrity)。
2. 複製「**應用程式簽署金鑰憑證**」的 **SHA-1**。
3. 開 [console.cloud.google.com](https://console.cloud.google.com) → API 和服務 → 憑證 →
   點 Maps 的 API key → Android 應用程式限制 → 「新增」→
   套件名稱 `com.silverbp.android` + 剛複製的 SHA-1 → 儲存。
4. 用內部測試裝的版本開運動地圖,**確認地圖有畫面**(灰白一片 = 指紋沒加對)。

## G. 封閉測試:建 Google Group + 開軌道

### G-1. 建立 Google Group(測試者管理最省力的方式)

1. 開 [groups.google.com](https://groups.google.com) →「**建立群組**」。
2. 填:
   - 群組名稱:`SilverBP Testers`
   - 群組電子郵件:`silverbp-testers`(會變成 `silverbp-testers@googlegroups.com`)
   - 群組說明:「SilverBP 封閉測試群組」
3. 「誰可以加入群組」→ 選「**任何人都可以要求加入**」
   (或「受邀使用者」然後你手動加 email — 前者讓測試者自助加入,較省事)。
4. 「誰可以查看對話」→ 群組成員。建立。

### G-2. 開封閉測試軌道

1. Play Console →「測試與發布」→「測試」→「**封閉測試**」→ 預設軌道
   「Alpha」→「管理軌道」→「建立新版本」。
2. 上傳同一個 AAB(內部測試用過的版本可直接「從程式庫新增」)→ 儲存。
3. 「**測試人員**」分頁 → 選「**Google 群組**」→ 貼 `silverbp-testers@googlegroups.com` → 儲存。
4. 「國家/地區」→ 至少勾 **台灣**(要含所有測試者所在地;可加美國/日本等)。
5. 「發布版本」→ 審核通過後(通常數小時~1 天),回到測試人員分頁:
   - 複製「**網頁加入連結**」:`https://play.google.com/apps/testing/com.silverbp.android`
   - Play 商店連結:`https://play.google.com/store/apps/details?id=com.silverbp.android`

### G-3. 測試者的加入流程(寫給測試者看的,三步)

1. 用自己的 Google 帳號加入群組:`https://groups.google.com/g/silverbp-testers`
   (點「要求加入群組」,群組主人核准)。
2. 點網頁加入連結 `https://play.google.com/apps/testing/com.silverbp.android`
   → 按「**成為測試人員**」。
3. 點 Play 商店連結安裝 app。**14 天內請不要退出測試或解除安裝。**

## H. 招募測試者(邀請文範本)

需要 **12 位**(建議湊 13–15 位留餘裕)。管道:家人朋友群組、FB 社團
(Android 台灣、app 互測社團)、PTT Android 板、Reddit r/TestMyApp、
「互測群」(注意:用互測群時自己也要幫別人測)。

可直接貼的邀請文(仿你看過的格式,自行調整):

> 【測試邀請】幫家裡長輩做的血壓管理 App,找 15 位測試者 🙏
>
> 大家好!我開發了一款專為長輩設計的血壓管理 App —— **SilverBP**。
>
> 不只是記血壓:
> 📷 **拿手機拍血壓計**,AI 自動辨識數值,長輩不用打字
> 🚶 GPS 散步/跑步追蹤 + 重訓記錄,運動前還會看血壓幫你把關
> 💊 用藥提醒、飲食鈉攝取追蹤(掃條碼就好)
> 🤖 內建 AI 健康教練,每週幫你排運動計畫、寫週報
> 🔒 資料全部存手機本機,可加密備份到自己的 Google Drive
>
> 目前正在進行 Google Play 封閉測試,需要真實使用者的回饋
> (尤其想知道:字夠不夠大?長輩操作會卡在哪?)。
>
> 👉 參與測試三步驟:
> 1️⃣ 加入 Google 群組(必要,才有測試權限):
> 🔗 https://groups.google.com/g/silverbp-testers
> 2️⃣ 點這個連結按「成為測試人員」:
> 🔗 https://play.google.com/apps/testing/com.silverbp.android
> 3️⃣ 從 Play 商店安裝:
> 🔗 https://play.google.com/store/apps/details?id=com.silverbp.android
>
> ⚠️ 小拜託:Google 規定測試者要**連續保持加入 14 天**,
> 安裝後請不要退出測試或解除安裝,偶爾打開記一筆血壓或散個步就超有幫助!
> 有任何 Bug 或建議請直接在群組留言或私訊我,感謝每一位幫忙的朋友 🙏

## I. 封測 14 天期間做什麼

1. **冒煙測試清單**(對應 2026-06 三波修復的高風險路徑,自己 + 請測試者抽測):
   - 全新安裝 → onboarding → **不登入 Google 按「稍後再說」** → 能進主畫面
   - 拍血壓計 → 旋轉螢幕 → 數值與照片還在 → 儲存(連點兩下)→ 歷史只有一筆
   - 開始 GPS 運動 → 殺掉 app → 重開 → 恢復卡 → 繼續
   - 結束運動 → 摘要頁 → 殺掉 app → 重開 → 直接進摘要可儲存
   - 重訓記幾組 → 按系統返回 → 再點開始 → 出現「繼續上次訓練」對話框
   - 掃只有每 100g 營養資料的條碼 → 確認頁出現換算/每 100g 提示
   - 設定 → 開啟 app 鎖(觸發加密遷移)→ 強制重開 → 正常解鎖、資料完整
   - 備份 → 匯出 → 「取代」匯入 → 中途按返回 → 資料完整(交易回滾)
   - 正式簽章版:運動地圖有顯示
2. **盯兩個報告**(每 2–3 天看一次):
   - 「測試與發布」→「Pre-launch report」:robo 自動爬出的 crash/無障礙問題
   - 「品質」→「Android vitals」→「Crashes & ANRs」
3. **維持測試者數量**:「封閉測試」頁會顯示目前 opted-in 人數,
   低於 12 立刻補人(退出再加入會重算該人的 14 天)。
4. 期間修 bug 可隨時上新版本到同軌道(versionCode +1),**不會重置 14 天**
   (14 天算的是測試者加入時長,不是版本)。

## J. 申請生產(正式)發布資格

1. 14 天 + 12 人達標後,「儀表板」會出現「**申請正式版存取權**
   (Apply for production)」按鈕。
2. 問卷誠實詳答(用我們的素材):
   - 「招募了哪些測試者?」→ 家人朋友 + Android 社群,共 N 位,涵蓋長輩實際使用情境
   - 「測試期間發現並修正了什麼?」→ 引用 `notes/prerelease-audit-2026-06-11.md`:
     多 agent 程式碼審查找出 87 項問題,上架前修復了相機權限崩潰、GPS 服務崩潰、
     備份還原原子性、資料庫加密遷移防護等(挑 3–5 個具體例子寫)
   - 「你的 app 已準備好的理由?」→ 單元測試 + 裝置冒煙清單 + pre-launch report 乾淨
3. 送出後 Google 審核(通常數天)。被拒會附原因,補測後可再申請。

## K. 正式發布(分階段)

1. 「測試與發布」→「**正式版**」→「建立新版本」→ 上傳 AAB(或從程式庫選)。
2. 確認 C 節所有表單都是「已完成」、健康聲明已**通過**。
3. 「發布版本」→ 選「**分階段發布**」→ 首階段 **10%**。
4. 觀察 1–2 天 Crashes & ANRs 無異常 → 回同頁把比例調 **50%** → 再 1–2 天 → **100%**。
5. 中途出大問題:「暫停階段發布」→ 修復 → versionCode+1 上新版接續。

## L. 發布之後

- 盯 Play Console →「品質」→ **Crashes & ANRs**;堆疊用 AAB 隨附的
  `mapping.txt` 自動反混淆(R8 已開;`-keepattributes SourceFile,LineNumberTable` 已設)。
- 回覆商店評論(高齡族群常把操作問題寫在評論)。
- 每次更新:versionCode+1 → 走內部 → 封閉 → 正式的同流程(已有生產資格,不用再 14 天)。

## M. 程式碼面剩餘事項(v1.1,詳見 notes/prerelease-audit-2026-06-11.md)

- [ ] LAN 同步補 LWW merge + tombstone 後重新開放配對入口(現藏於 `BuildConfig.DEBUG`)
- [ ] 本地化補齊:6 個中文-only 字串檔、ViewModel 內寫死的錯誤訊息
- [ ] Chat 模型下載入口、「去量血壓」按鈕導航、器材 OCR 欄位(卡路里/心率/樓層)顯示
- [ ] 重訓 process-death checkpoint、`HealthConnectBpBridge` 的 clientRecordVersion 修復、
      `EncryptedSharedPreferences` 棄用 API 遷移

---

## N. Phase 3 — Premium 訂閱上線(開發人員手動,無法由程式碼自動化)

> ⚠️ **本整節全是 Play Console / Google 後台操作,程式碼無法代勞。** App 端的
> Billing 串接、付費牆、entitlement 與付費閘已經寫好(產品 ID `silverbp_premium`),
> 但訂閱方案、商店金流、稅務、價格與測試帳號**只能在 Play Console 手動建立**。
> 模擬器無法測真實購買 —— 必須用實機 + 已加入授權測試清單的帳號才買得到。
> ⚠️ 此外:release buildType 已覆寫 `PREMIUM_ENFORCED=true`;正式向使用者收費前,
> 務必照 N-5 用實機測完整購買/解鎖流程,避免 enforced 版本把功能鎖住卻買不到 Premium。

### N-1. 建立付款(商家)設定檔 ⚠️ 最優先,需稅務/收款資料審核

路徑:Play Console 首頁 → 左側「**設定**」→「**付款設定檔**」(或頂部出現的
「設定付款設定檔以銷售付費內容」橫幅)。

1. 按「**建立付款設定檔**」。準備:**法定姓名/營業名稱、地址、電話、稅務資訊**
   (台灣個人填身分證字號/統編,依畫面指示),以及**收款銀行帳戶**。
2. 填完送出 → Google 會審核商家身分(通常數小時~數天)。
   ⚠️ **付款設定檔未通過前,Subscriptions 頁無法啟用商品**,所以這關要先清。
3. 同頁設定**收款幣別**與**稅務表單**(台灣賣家通常為自然人/個人,依指示填)。

### N-2. 建立訂閱商品 silverbp_premium + 兩個基本方案 ⚠️ 產品 ID 不可改

路徑:左側「**獲利**(Monetize)」→「**產品**」→「**訂閱**」→「**建立訂閱**」。

1. **訂閱 ID(product ID)**:輸入 `silverbp_premium`(⚠️ 必須與 App 內常數
   `PREMIUM_PRODUCT_ID` 完全一致,**建立後不可更改**)。名稱填 `SilverBP Premium`。
2. 建立後進入該訂閱 →「**基本方案**(Base plans)」→「**新增基本方案**」,建**兩個**:
   - 基本方案 A:ID `premium-monthly`,計費週期「**每月**」,自動續訂。
     價格(台灣):**NT$90**。
   - 基本方案 B:ID `premium-yearly`,計費週期「**每年**」,自動續訂。
     價格(台灣):**NT$750**。
3. **年繳加 7 天免費試用**:在 `premium-yearly` 方案下 →「**新增優惠**(Offer)」→
   類型選「**免費試用**(Free trial)」→ 期間 **7 天** → 適用對象「**新訂閱者**」→
   資格條件:從未訂閱過。儲存並**啟用該優惠**。
4. **台灣定價**:每個基本方案的價格頁,確認「**國家/地區與價格**」含**台灣 (TWD)**,
   金額如上(NT$90 / NT$750)。其他國家可讓 Google 自動換算或先不開放。
5. **啟用**:把訂閱本身、兩個基本方案、年繳免費試用優惠全部按「**啟用**(Activate)」。
   ⚠️ 草稿(未啟用)狀態的方案,App 端 `queryProductDetails()` 抓不到,付費牆會是空的。

### N-2.1. 防止重複領取免費試用(濫用防範)

> 「怎麼防範用戶一直刷新 7 天免費試用?」——結論:**Google Play 在帳號層級自動擋,
> 我們 App 端沒有可被重置的試用邏輯**,幾乎不用寫程式。此節說明機制與殘留風險。

1. **Play 帳號級資格(主要防線)**:免費試用是 Play 訂閱的「**優惠(offer)**」,資格已設成
   「**新訂閱者 / 從未訂閱過**」(見 N-2 步驟 3)。Play 在 **Google 帳號層級**記錄試用使用紀錄,
   **跨重裝、換機、取消後再訂都記得**;用過試用的帳號**不會再被授予試用**,會直接照原價收費。
   → 同一帳號沒有「刷新試用」的空間。
2. **App 端無 client-side 漏洞**(已稽核 `billing/EntitlementManager.kt`、`PaywallViewModel.kt`):
   - 試用**完全由 Play 發放**;App 內 `PlanOption.hasFreeTrial` **只用來顯示「7 天試用」標籤**,
     不發放任何權益。
   - `entitlement` **只認 Play 真實購買**(DataStore 快取僅在 Play 回報 Premium 時寫入 + 即時
     `refresh()` 查 Play)。**清除 App 資料 / 重新安裝不會重置試用**——試用記在使用者的 Google
     帳號,不在 App。→ 客戶端沒有可被重置或偽造的點。
3. **殘留風險 + 緩解**:唯一擋不住的是「**同一人開多個 Google 帳號**(各自綁新的付款方式)
   重複領」。緩解:
   - Play 自家的防濫用 / 詐騙偵測;試用**要求預先綁定付款方式**(提高門檻)。
   - 試用只掛在**年繳**方案 → 試用結束未取消會被收**一整年**,濫用者每週都得「換帳號 + 換卡 +
     試用前取消」,極不划算。
   - 若要更嚴可:縮短或移除試用、僅保留年繳試用、或加入伺服器端驗證(本 App 為**離線優先、
     無伺服器**,故不採用)。
4. **附帶澄清(與試用不同)**:血糖「**每位成員免費 10 筆**」(`FREE_GLUCOSE_LIMIT`)是
   **本地計數**,重裝會重置——但重裝同時**刪光所有資料**(自損),且 App 離線優先,此類免費額度
   本質上就是本地的。列為**已知且可接受**,非試用問題。付費閘總覽見 **N-5.1**。

### N-3. App content:重跑 IARC + 標記內含購買 ⚠️ 推翻 C-4 的舊答案

> 原 C-4 內容分級問卷把「數位商品購買」答「**否**」。加了訂閱後**必須改答「是」**,
> 否則商店資訊與分級會與實際不符,可能被下架。

1. 路徑:政策 → 應用程式內容 →「**內容分級**」→「**重新開始問卷 / 管理**」。
2. 重答時,「**應用程式是否讓使用者購買數位商品?**」→ 改為 **是**。
   其餘維持 C-4 的誠實答案(無暴力/性/賭博等)。送出取得新分級 → 儲存。
3. 路徑:「**商店資訊**」→ 確認頁面標記「**內含應用程式內購買**(Contains in-app
   purchases)」已**自動勾起**(建立啟用中的訂閱後通常會自動顯示);若有手動開關,打開它。
4. 若先前 C-6 的金融功能、或目標對象表單因加購買而需複查,一併據實更新。

### N-4. Settings → 授權測試(License testing):加測試帳號 ⚠️ 沒這步買不了

路徑:Play Console 首頁(**帳戶層級**,不是單一 app)→ 左側「**設定**」→
「**授權測試**(License testing)」。

1. 在「**授權測試人員**」清單貼上要測購買的 **Google 帳號 email**
   (自己 + 封測 Google Group 成員),一行一個。
2. 「**授權回應**」維持 `RESPOND_NORMALLY`。儲存。
3. 效果:這些帳號在**已發布到測試軌道的版本**上,可走完真實購買流程但**不會真的扣款**
   (顯示為測試卡),且可立即取消/重買做迴歸測試。
   ⚠️ 仍需用**實機**(模擬器無 Google Play 結帳)+ 該帳號**已加入 N-2 商品所屬軌道的測試者**。

### N-5. 正式收費時:確認 PREMIUM_ENFORCED release 覆寫並重出 AAB

> debug/defaultConfig 仍是 `PREMIUM_ENFORCED=false`,方便本地測試;release buildType
> 已覆寫成 `true`,正式 AAB 會照真實 entitlement 鎖/解鎖付費功能。

1. 確認 `app/build.gradle.kts` 的 `buildTypes { release { … } }` 內仍有:
   ```kotlin
   buildConfigField("boolean", "PREMIUM_ENFORCED", "true")
   ```
2. 依**附錄三**調升 `versionCode`(+1)與 `versionName`,測試全綠,重新 `./gradlew :app:bundleRelease`。
3. 把新 AAB 走 內部 → 封閉 → 正式 的同流程上架。
   ⚠️ **務必先確認 N-1~N-4 全部就緒且訂閱商品為「啟用」**,否則 enforced 版本會把功能鎖住
   卻又買不到 Premium,使用者會卡死。
4. 出 enforced 版本前,在實機用 N-4 測試帳號實際走一次「看到付費牆 → 購買 → 解鎖」確認無誤。

### N-5.1. 付費閘清單(`PREMIUM_ENFORCED=true` 後逐項驗證)⚠️ 翻 enforced 必看

> 所有付費閘都已接好,但 beta 期被 `isPremium()` 永遠回 `true` 蓋掉(見 N-5)。翻成 enforced 後,
> 用**未購買**的 N-4 測試帳號逐項確認「免費版確實被擋、購買後確實解鎖」。
> `isPremium()` 疊了 `BuildConfig.PREMIUM_ENFORCED` + DEBUG 覆寫 + 實際 entitlement(見 `billing/EntitlementManager`);
> 付費閘一律呼叫 `isPremium()`,不可直接讀原始 entitlement。

| 功能 | 免費版 | Premium | 程式位置 |
|---|---|---|---|
| **血糖紀錄筆數** | 每位成員 **10 筆**(`FREE_GLUCOSE_LIMIT=10`),第 11 筆觸發付費牆;**編輯既有不算** | 無限 | `ui/confirm/ConfirmGlucoseViewModel` |
| **家人多成員** | **不能新增**家人成員(本人自己不擋) | 可新增/管理 | `ui/member/MemberManagementScreen` |
| **AI 聊天 context 額度** | context 視窗**砍半**(`freeContextDivisor=2`,非全擋) | 完整 context | `ui/chat/ChatViewModel` |
| **教練週報 AI 敘述** | 看得到數字/週報,**無 AI 文字敘述** | 有 AI 生成敘述 | `ui/coach/CoachWeeklyReportViewModel` |
| **PDF 報告** | 封面 + 摘要 | **完整明細**(`includeDetail = isPremium()`) | `ui/report/ReportViewModel` |

**永遠免費(無 gate,翻 enforced 後不可被連帶鎖到)**:血壓記錄、**體重(明確 never gated)**、BMI、統一今日紀錄、Insights 基本圖表、血糖前 10 筆、週報數字、摘要 PDF。

驗證重點:翻 enforced 後務必確認(1)上述「免費」項目**沒有被誤鎖**(尤其血壓/體重);(2)五個付費閘在**未購買時擋、購買後解鎖**。

### N-6. 發放 6 個月促銷代碼給封測 Google Group(老用戶 grandfathering)

> 目的:beta 期間免費試用過的封測成員,在轉收費後仍能免費續用一段時間,作為回饋。

1. 路徑:「**獲利**」→「**促銷代碼**(Promotions / Promo codes)」→「**建立新的促銷活動**」。
2. 類型選「**訂閱**」→ 綁定 `silverbp_premium`(年繳方案)→ 優惠設「**前 6 個月免費**」
   或產生「**一次性兌換碼**」批次(可指定到期日)。
3. 數量:依封測 Google Group(`silverbp-testers@googlegroups.com`)實際人數產生(建議多備幾組)。
4. 把代碼透過 Google Group 公告/私訊發給成員,附**兌換步驟**:Play 商店 → 個人資料 →
   「付款與訂閱」→「兌換代碼」→ 輸入 → 套用到 SilverBP Premium。
   ⚠️ 促銷代碼有**到期日**與**地區限制**,產生時確認含**台灣**且效期足夠涵蓋發放時程。

---

## 附錄一:一次性設定 — 簽章 keystore

> 實際使用中的上傳金鑰:`~/keystores/silverbp-upload-2.jks`(alias `upload`,
> 2026-06-12 建立,SHA1 `CA:35:03:AC:C5:D5:FA:E1:5A:A6:2D:82:9D:89:57:0E:3D:84:51:43`)。
> 密碼存在密碼管理器,**請另外備份 .jks 檔**——遺失即無法更新 app。
> (`~/keystores/silverbp-upload.jks` 是 2026-05-26 的舊金鑰,密碼不明、未使用。)

非互動式重建(如需新建另一把)範例:

```sh
keytool -genkeypair -v -keystore ~/keystores/silverbp-upload-2.jks \
  -alias upload -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass '<PW>' -keypass '<PW>' \
  -dname "CN=SilverBP, OU=Mobile, O=SilverBP, L=Taipei, S=Taiwan, C=TW"
```

加進 `local.properties`(**絕不提交**;四項簽章值與 Maps key 缺一不可):

```properties
KEYSTORE_PATH=/Users/<你>/keystores/silverbp-upload-2.jks
KEYSTORE_PASS=…
KEY_ALIAS=upload
KEY_PASS=…
MAPS_API_KEY=AIza…
```

`assembleRelease` / `bundleRelease` 會在任一 `KEYSTORE_*` / `KEY_ALIAS` / `KEY_PASS`
值缺漏時**直接失敗**;不會退回 debug 簽章。debug/test 任務仍可在沒有 release
簽章的全新 clone 上執行。

## 附錄二:一次性設定 — 限制 Maps API key

Google Cloud Console → 憑證 → 該 Maps key:

- 應用程式限制:**Android 應用程式**。
- 加入**套件名稱** `com.silverbp.android` + debug 與 release/upload 兩把金鑰的 **SHA-1**:
  ```sh
  keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey   # debug
  keytool -list -v -keystore ~/keystores/silverbp-upload-2.jks -alias upload      # upload key
  ```
  使用 Play App Signing 後,還要加 **App signing key** 的 SHA-1(見 F 節)。

`MAPS_API_KEY` 留空時 release 建置(`assembleRelease`/`bundleRelease`)會**直接失敗**
— 見 `app/build.gradle.kts`。

## 附錄三:每次發布前檢查

1. `app/build.gradle.kts` 調升 `versionCode`(每次上傳必 +1)與 `versionName`。
2. Room schema 有變動時:調升 `SilverBpDatabase.kt` 的 `version`、新增 `MIGRATION_*`,
   並確認新的 `app/schemas/.../<n>.json` 已提交。
3. 測試全綠:
   ```sh
   ./gradlew :app:testDebugUnitTest
   ./gradlew :app:connectedDebugAndroidTest   # 需要裝置/模擬器;跑 RoomMigrationTest、DbCipher…
   ```

## 附錄四:備註

- 開啟靜態加密時,`data_extraction_rules.xml` / `SilverBpBackupAgent` 會把
  SQLCipher 資料庫排除在雲端備份之外 — schema 變動後請再驗證一次。
- 隱私政策由 `/docs` 透過 GitHub Pages 提供;`BuildConfig.PRIVACY_POLICY_URL`
  注入網址,翻譯時不會弄壞連結。
- Play Console 介面文字隨版本微調,找不到選單時用左側搜尋框搜關鍵字
  (如「健康」「前景服務」「資料安全」)。

## 附錄五:商店文案定稿(D 節用)

### 完整說明 zh-TW(≤4000 字)

```
SilverBP 是一款專為長輩與家人設計的血壓管理 App。介面字大、操作簡單,
從「拍照記血壓」到 AI 健康教練,幫你把每天的健康紀錄輕鬆管理好。

【拍照記血壓,不用打字】
拿手機對準血壓計螢幕拍一張,App 自動辨識收縮壓、舒張壓與脈搏並填入。
辨識可使用支援的裝置端模型，或自備金鑰使用雲端服務。以 Gemini 處理健康資料前，
需確認使用付費方案的 Gemini API。你也可以手動輸入或修改讀值後再儲存。

【血壓趨勢與報告】
所有紀錄自動整理成趨勢圖,可依 7 天、30 天或自訂區間查看。
一鍵產生 PDF 報告,回診時分享給醫師或家人。

【運動追蹤】
走路、快走、跑步、騎車可用 GPS 即時記錄路線、距離與配速,地圖上看得到走過的路。
在健身房使用跑步機、飛輪、滑步機、划船機、登階機時,也能拍照辨識面板數據。
達成目標還能解鎖獎章。

【用藥提醒】
建立藥物與服藥時間,App 準時通知,直接在通知上點「已服用」即可打卡,
幫長輩不漏吃藥。

【飲食與鈉攝取】
掃描包裝食品條碼自動帶入營養資訊,或拍照記錄餐點,
追蹤鈉攝取的高/中/低,提醒高血壓族群留意鹽分。

【AI 健康教練】
依你的血壓、運動、睡眠與飲食資料,每週給你個人化的生活建議與週報摘要;
也能用聊天方式詢問健康習慣問題。

【步數與睡眠】
透過 Health Connect 同步每日步數與睡眠時數,納入週報與獎章統計。

【Health Connect 整合】
經你同意後,可將血壓、血糖、體重、運動與飲食寫入 Health Connect,與其他健康 App 共用;
步數、睡眠、營養與體重則可讀取回來。

【你的資料,你作主】
所有紀錄預設只存在你的手機本機。可選擇啟用 AES-256 本機加密,或加密備份到你自己的
Google Drive,並用回復碼或指紋/臉部解鎖保護隱私。雲端 AI、Drive 備份與
Health Connect 皆為選用功能。照片可使用 Gemini、OpenAI 或 Anthropic。聊天與教練
文字功能另可選擇 xAI（Grok）。只有你使用自己的 xAI API 金鑰，在 AI 教練主動發起
Grok Voice 通話時，App 才會將麥克風音訊即時串流至 xAI，並接收合成語音回覆。
你可選擇附上唯讀的血壓與訓練摘要。雲端 AI 費用由你的 API 帳戶負擔，Premium 不含這些費用。

【選用的 Premium 進階】
核心記錄永久免費,而且整個 App 沒有廣告。若選購 Premium,可額外解鎖:新增與管理
多位家人成員、PDF 報告完整明細、AI 教練更完整的對話脈絡與週報文字敘述,以及無限筆血糖記錄。

⚠️ 本應用程式僅供健康記錄與個人參考,非醫療器材,不提供醫療診斷或治療建議。
如有身體不適或數值異常,請諮詢專業醫療人員。
```

### en-US(新增翻譯時用)

- 簡短(≤80):`Photo BP logging, GPS exercise, medication reminders & an AI health coach.`
- 完整:

```
SilverBP is a blood-pressure manager built for seniors and their families.
Large text, simple taps — from snapping a photo of your monitor to an AI
health coach, it keeps every day's health records easy to manage.

Log BP by photo — no typing
Point your phone at the monitor's screen and SilverBP reads the systolic,
diastolic and pulse for you. Use a supported on-device model or bring your
own key for cloud recognition. To send health data to Gemini, you must
confirm you use the paid Gemini API tier. You can always enter or correct
readings manually before saving.

Trends & reports
Readings turn into trend charts (7-day, 30-day or custom ranges). Generate a
PDF report in one tap to share with your doctor or family.

Exercise tracking
Track walks, brisk walks, runs and rides with live GPS route, distance and
pace on a map. At the gym, snap the console of a treadmill, bike, elliptical,
rower or stair climber to log it. Earn medals as you hit your goals.

Medication reminders
Add medicines and times; SilverBP notifies you on schedule and lets you tap
"Taken" right from the notification.

Food & sodium
Scan a packaged-food barcode for nutrition info, or photograph a meal, and
keep an eye on low/medium/high sodium intake.

AI health coach
Based on your blood pressure, exercise, sleep and nutrition, get a weekly
personalized plan and report summary — or just chat about healthy habits.

Steps & sleep
Sync daily steps and sleep via Health Connect, folded into your weekly
summary and medals.

Health Connect
With your consent, write blood pressure, blood glucose, weight, exercise and
nutrition to Health Connect to share with other health apps; read steps, sleep,
nutrition and weight back in.

Your data, your control
By default everything stays on your phone. You can optionally enable AES-256
at-rest encryption, or back up — encrypted — to your own Google Drive and
protect it with a recovery code or fingerprint/face unlock. Cloud AI, Drive
backup and Health Connect are optional. Gemini, OpenAI and Anthropic support
photos. For text in Chat and Coach you can also choose xAI (Grok). SilverBP
streams microphone audio to xAI only when you start a Grok Voice call in AI
Coach using your own xAI API key. You can include read-only blood pressure
and training summaries. xAI returns synthesized speech. Any API
charges are billed to your provider account and are separate from Premium.

Optional Premium
Core logging is free forever, and the whole app is ad-free. Premium adds:
multiple family-member profiles, full PDF report details, an expanded AI coach
context (richer chat plus written weekly-report summaries), and unlimited
blood-glucose logging.

Not a medical device; for personal health reference only. It does not provide
medical diagnosis or treatment advice. If you feel unwell or see abnormal
readings, please consult a healthcare professional.
```
