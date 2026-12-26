# tokaWorlds

世界管理、批次更名、資料連動與舊物品轉換。操作先加入待辦，檢查後再排程執行。

## 主要功能

- **啟用／停用世界**：啟用時載入既有地圖，停用時關閉世界但保留地圖資料。
- **批次更名**：一次排好多個世界的更名，一起執行；可連動相容版本 tokaPortal 的住家與 tokaLand 的領地。
- **待辦清單**：操作加入自己的待辦，檢查後排程執行，可延遲 0–3600 秒。
- **玩家安全**：停用或更名前，先把玩家移到安全世界。更名完成後嘗試送回原座標；停用成功後玩家留在安全世界。目標世界已存在時不會被覆蓋。
- **舊物品轉換**：玩家上線時，把舊核心留下、現在已無法辨識的物品換成指定的新物品，並留下紀錄。

## 指令

輸入 `/world admin` 開啟管理視窗；主控台可使用下列指令。`/world help` 查看完整說明。

| 指令 | 用法 | 說明 | 權限 |
| --- | --- | --- | --- |
| `list` | `/world list` | 列出世界與啟用狀態、線上人數 | `tokaWorlds.admin` |
| `mount` | `/world mount <世界>` | 加入待辦：啟用 | `tokaWorlds.admin` |
| `unmount` | `/world unmount <世界>` | 加入待辦：停用世界，保留地圖 | `tokaWorlds.admin` |
| `rename` | `/world rename <A> <B> [--link｜--no-link]` | 加入待辦：更名；`--link` 連動 tokaPortal／tokaLand，`--no-link` 只改地圖資料夾 | `tokaWorlds.admin` |
| `plan`、`check` | `/world plan`、`/world check` | 查看待辦／檢查全部待辦 | `tokaWorlds.admin` |
| `confirm` | `/world confirm [秒數]` | 排程執行，延遲 0–3600 秒，預設 0 | `tokaWorlds.admin` |
| `clear`、`cancel` | `/world clear`、`/world cancel` | 清空自己的待辦／工作開始前取消排程 | `tokaWorlds.admin` |
| `resend` | `/world resend [半徑]` | 重送周圍連接方塊，只影響自己的畫面；半徑 1–48，預設 16 | `tokaWorlds.admin` |
| `return` | `/world return` | 回到維護前的位置 | 所有人 |
| `reload` | `/world reload` | 重新讀取設定與語言 | `tokaWorlds.admin` |
| `redraw` | `/world redraw [世界] [半徑]`、`redraw area <世界> <x1> <z1> <x2> <z2>` | 重繪地圖圖塊；`area` 用方塊座標 | `tokaWorlds.admin` |
| `block` | `/world block <世界> <x> <y> <z> <方塊編號[:資料]>` | 放置單一方塊 | `tokaWorlds.admin` |
| `web` | `/world web [世界] [半徑]` | 取得網頁地圖連結與臨時代碼；半徑 1–32，預設 8 | `tokaWorlds.admin` |
| `web token` | `/world web token <create｜show｜revoke <末四碼>>` | 管理常駐代碼 | `tokaWorlds.admin` 及 `tokaWorlds.edit` |
| `web check` | `/world web check` | 檢查網頁地圖狀態 | `tokaWorlds.admin` 及 `tokaWorlds.edit` |
| `maintain`、`mark`、`regen`、`restore` 等 | 見[區塊重生](#區塊重生) | 區塊重生與備份還原 | `tokaWorlds.admin` |
| `proposals`、`approve`、`reject`、`point` | 見[網頁地圖](#網頁地圖) | 網頁提案與定位點 | `tokaWorlds.admin` |
| `biome`、`palette` | 見[生物群系自動修復](#生物群系自動修復)、[調色盤全面掃描](#調色盤全面掃描) | 背景修復工作 | `tokaWorlds.admin` |

| 權限 | 說明 | 預設 |
| --- | --- | --- |
| `tokaWorlds.use` | 使用 `/world return` | 所有人 |
| `tokaWorlds.admin` | 世界管理 | OP |
| `tokaWorlds.edit` | 常駐代碼、網頁地圖檢查；產生的臨時代碼可修改道路規劃 | OP |

建議流程：`rename A B` → `plan` → `check` → `confirm 30`。每位管理員有各自的待辦；伺服器預設世界不能線上停用或更名；執行中途失敗會停止，已完成的項目保留；重新啟動後待辦需重新檢查與確認。

## 區塊重生

限 LevelDB 世界。`/world admin` 視窗的「區塊重生」可以完成下列全部操作並查看進度。執行中，線上管理員的快捷欄上方每秒顯示進度；指令用 `/world regen` 查看。

1. `/world maintain [世界]`：進入維護，期間新產生的區塊自動列入重生清單；再輸入一次退出。
2. `/world mark [半徑] [--force]`（不需進入維護）：標記腳下周圍的區塊，`unmark` 取消、`marks` 查看。與領地重疊時需 `--force`，套用時整塊領地（含下級）刪除；自動列入的區塊有領地則略過。
3. 玩家都離開該世界後，`/world regen <世界>` 預覽、`/world regen confirm [秒數]` 執行；`status`、`pause`、`resume`、`cancel` 控制進行中的工作。
4. 刪除前會備份到 `plugins/tokaWorlds/regen/`，用 `/world restore` 列出備份、`/world restore <備份編號>` 還原；沒還原的區塊在退出維護後、有人經過時重新產生。

一次最多 `regen.max-chunks` 個（預設 64）。備份超過 `regen.backup-days`（30 天）或總量超過 `regen.backup-max-mb`（1024）時自動從最舊的刪除，最新一份保留。

### 網頁地圖

`web.enabled` 開啟後可在網頁看各世界的俯視地圖。地圖逐步繪製已載入世界中已產生的區塊（預設世界先畫，出生點往外；地獄畫基岩頂以下），有玩家在線時放慢；之後每小時再補新的部分。

#### 瀏覽與圖層

點選地圖可查看已顯示的區域、設施與領地，包含名稱、範圍與大小。領地擁有者由 tokaLand 提供。手機版可收合底部面板，使用地圖工具列。

- 搜尋名稱或群組，或篩選已顯示、已隱藏的圖層。搜尋與篩選只改變清單。
- 群組勾選框切換符合篩選的圖層，橫線代表部分選取。全部顯示、全部隱藏及重設套用至目前世界的完整清單。
- 拖曳滑桿調整各圖層透明度。名稱標籤與區塊格線可分別開關。瀏覽器依世界保存設定。
- 高度需要 tokaTerrain 與 `web.heights.enabled`。縮放至少 0.5 倍顯示高度，2 倍以上才顯示細線及數字。線上玩家由 `web.players.enabled` 控制，開啟時約每四秒更新。

自訂圖層放在 `plugins/tokaWorlds/overlays/`，每個 JSON 檔案一層，伺服器約每 30 秒重讀，網頁約每分鐘更新。同一世界、群組及名稱共用顯示設定。群組可用 `terrain`、`road`、`rail`、`admin`，其餘歸入其他。所有能瀏覽該世界的人都能看到自訂圖層，群組只作分類。

```json
{"world":"world","group":"rail","name":"鐵路","color":"#ff7a1a","lines":[[[0,0],[32,0]]],"points":[{"x":0,"z":0,"name":"車站"}]}
```

#### 斷線與道路草稿

網路暫時中斷時保留畫面、選區與代碼。網路恢復或回到分頁時重新連線。連線失敗後依序等待 2、5、10、15、30 秒，之後每 30 秒重試。遇到限流時至少等候一分鐘。遊戲伺服器重啟後，臨時代碼失效，請重新取得。常駐代碼可繼續使用。

未確認的道路修改依世界暫存在本分頁，重新整理後可檢視。重連不會自動送出修改。選取草稿核對操作、道路編號和座標，再按「確認送出」。若相同修改已生效，不會重複提交。若原始座標與伺服器資料不同，請先核對。批次草稿逐筆確認。關閉分頁前可複製草稿保留紀錄。

編輯模式 (輸入代碼後) 可按「定位點」在地圖上點選，自動編號；遊戲內 `/world point tp <編號>` 前往，站到正確位置後 `/world point set <編號>`。另有 `list`、`add [說明]`、`note`、`remove`。定位點只記座標，不公開顯示。

`web.public` 開啟時任何人打開網址就能唯讀瀏覽（可看到所有建築）。框選需要代碼：管理員用 `/world web [世界] [半徑]` 產生 30 分鐘有效的代碼與連結，在網頁輸入代碼（或直接開連結）後可在該世界框選送出提案。`web.public-url` 留空時連結用伺服器 IP 加 `web.port`（預設 8805，防火牆要開放）。

伺服器用 `/world proposals` 查看提案。`/world approve [編號]`（只有一個提案時可省略）同意後直接備份並刪除整批，不需進入維護；世界裡有玩家時，等全部離開才開始（`/world regen cancel` 取消，重啟後不會自動接續）。含領地的區塊略過，加 `--force` 才連領地刪除。`reject <編號>` 退回。對外開放建議設定 `web.keystore` 使用 HTTPS。像素字型為[縫合像素字型](https://github.com/TakWolf/fusion-pixel-font)（SIL OFL）。

## 設定 config.yml

`/world reload` 重新讀取語言與多數數值；世界載入、儲存、網頁伺服器與各項開關（`enabled`）需重新啟動。其餘選項說明寫在檔案內。

| key | 預設 | 說明 |
| --- | --- | --- |
| `language` | `zh-TW` | 訊息與網頁地圖的語言：`zh-TW`、`en-US` |
| `reserved-names` | help、list、set、del、edit | 不可作為世界名稱的字 |
| `link-on-rename` | `true` | 更名時是否預設連動相容版本 tokaPortal 與 tokaLand 的資料 |
| `storage.backend` | `sqlite` | 儲存格式：`sqlite`、`json`、`yaml`；切換前需停服並搬遷資料，不能只改設定 |
| `evacuation-world` | 空白 | 停用或更名時，玩家被移往的世界；空白使用預設世界 |
| `slow-operation-ms` | `200` | 世界操作耗時超過此毫秒數時，後台耗時紀錄改用警告色 |
| `legacy-items` | 903、879 兩筆 | 舊物品編號轉換規則，`to` 為新物品（留空或 `remove` 代表移除），`per-item` 為每個舊物換幾個 |

物品轉換紀錄寫在 `plugins/tokaWorlds/legacy-items.log`，可依此手動還原。

## 生物群系自動修復

轉換自舊版地圖的世界，生物群系常全是海洋。將 `biome-repair.enabled` 設為 `true` 並在 `biome-repair.worlds` 列出世界後，伺服器無人時依地表方塊逐區塊推測並寫回，原資料備份在 `plugins/tokaWorlds/biome-repair/<世界>/`。用 `/world biome status｜pause｜resume｜restore <世界>` 查看與控制。

## 調色盤全面掃描

預設關閉。將 `palette-repair.enabled` 設為 `true` 並在 `palette-repair.worlds` 列出世界後，逐區塊載入並把核心整理過調色盤的區塊存回。需要「讀取時整理調色盤」的核心，否則改寫數為 0。**不備份區塊內容**，要備份請先複製整個世界資料夾。用 `/world palette status｜pause｜resume` 查看與控制。

## 疑難排解

- **為什麼 `confirm` 說尚未檢查？** 請先執行 `/world check`，待辦有變動後需重新檢查。
- **更名連動無法通過檢查？** 確認該次更名使用 `--link`，或 `link-on-rename` 為 `true`。住家連動只支援轉接程式認得的 tokaPortal 住家格式。遇到不支援的格式時，需更新轉接程式，或以 `--no-link` 只更名世界。
- **更名後玩家沒有被送回原位？** 世界恢復且服務正常後，可輸入 `/world return`。停用世界成功時不會保留該世界的返回紀錄。

定位點傳送的補齊使用 `teleport`，`tp` 仍可手動輸入。

## 依賴

### 必要

| 項目 | 用途 |
| --- | --- |
| Nukkit | 伺服器核心 |

### 選用

| 項目 | 用途 |
| --- | --- |
| tokaLand | 改名時連動領地、地圖圖層 |
| tokaPortal | 改名時連動住家與傳送點 |
| tokaRegions | 地圖的區域圖層 |
| tokaTerrain | 地圖的道路與高度資料 |

jar 內已包含，不需另外安裝：tokaStorage（GPL-3.0）、tokaI18n（GPL-3.0）、Gson（Apache-2.0）、SnakeYAML（Apache-2.0）、SQLite JDBC（Apache-2.0）、SLF4J（MIT）。

Java 版本見 `pom.xml`。建置：`build.ps1`。

## 授權

以 [GNU General Public License v3.0](LICENSE) 授權。

Copyright © zisunny104 與貢獻者。

[授權沿革與致謝](ACKNOWLEDGMENTS.md)


## 指令入口

`/world` 顯示插件簡介與可用入口，`/world help` 查看完整指令說明。
`/world admin` 開啟管理視窗，需具備對應管理權限。
後台使用文字指令；視窗需在遊戲內開啟。

### 地圖測試

執行 `node --test tests/web/*.mjs`。瀏覽器測試使用隔離的 Chrome 設定檔與模擬資料，可用 `CHROME_BIN` 指定執行檔。找不到 Chrome 時略過瀏覽器測試。
