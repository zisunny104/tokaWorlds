# tokaWorlds

世界管理、批次更名、資料連動與舊物品轉換。操作先加入待辦，檢查後再排程執行。

## 主要功能

- **啟用／停用世界**：啟用時載入既有地圖，停用時關閉世界但保留地圖資料。
- **批次更名**：一次排好多個世界的更名，一起執行；可連動相容版本 tokaPortal 的住家與 tokaLand 的領地。
- **待辦清單**：操作加入自己的待辦，檢查後排程執行，可延遲 0–3600 秒。
- **玩家安全**：停用或更名前，先把玩家移到安全世界。更名完成後嘗試送回原座標；停用成功後玩家留在安全世界。目標世界已存在時不會被覆蓋。
- **舊物品轉換**：玩家上線時，把舊核心留下、現在已無法辨識的物品換成指定的新物品，並留下紀錄。

## 玩家指令

| 指令 | 用法 | 說明 |
| --- | --- | --- |
| `/world return` | `/world return` | 世界維護後若尚未回到原位置，手動回去 |

## 管理指令

輸入 `/world` 開啟管理視窗；主控台可使用下列指令。`/world help` 查看完整說明。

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

| 權限 | 說明 | 預設 |
| --- | --- | --- |
| `tokaWorlds.use` | 使用 `/world return` | 所有人 |
| `tokaWorlds.admin` | 世界管理 | OP |

建議流程：`rename A B` → `plan` → `check` → `confirm 30`。每位管理員有各自的待辦；伺服器預設世界不能線上停用或更名；執行中途失敗會停止，已完成的項目保留；重新啟動後待辦需重新檢查與確認。

## 區塊重生

限 LevelDB 世界。

1. `/world maintain [世界]`：進入維護，期間新產生的區塊自動列入重生清單；再輸入一次退出。
2. `/world mark [半徑] [--force]`：標記腳下周圍的區塊；`unmark` 取消、`marks` 查看。與領地重疊時需 `--force`，套用時整塊領地（含下級）刪除。
3. 所有玩家離開該世界後，`/world regen <世界>` 預覽、`/world regen confirm` 執行。刪除前會備份到 `plugins/tokaWorlds/regen/`。
4. `/world restore <備份編號>` 還原；退出維護後，沒還原的區塊在有人經過時重新產生。

`confirm 秒數` 可延後執行；`status`、`pause`、`resume`、`cancel` 控制進行中的工作，執行期間禁止進入該世界。

網頁地圖（`web.enabled`，預設關閉）：`/world web [世界] [半徑]` 取得 30 分鐘有效的連結，在俯視圖上框選後送出；伺服器用 `/world proposals` 查看、`approve`／`reject` 決定。網頁無法刪除任何東西。畫好的地圖快取在 `map-cache/`；沒有玩家在線時自動補完已載入世界出生點周圍（`web.cache`），網頁上的「更新」重畫目前範圍。像素字型（[縫合像素字型](https://github.com/TakWolf/fusion-pixel-font)，SIL OFL）啟用網頁後下載一次並以 SHA-256 驗證。對外開放時建議設定 `web.keystore` 使用 HTTPS。

目前有領地的自動記錄區塊會略過。一次處理的上限由 `regen.max-chunks` 控制，預設 1，手動標記的優先。

## 設定 config.yml

變更後需重新啟動。

| key | 預設 | 說明 |
| --- | --- | --- |
| `language` | `zh-TW` | 訊息語言 |
| `reserved-names` | help、list、set、del、edit | 不可作為世界名稱的字 |
| `link-on-rename` | `true` | 更名時是否預設連動相容版本 tokaPortal 與 tokaLand 的資料 |
| `storage.backend` | `sqlite` | 儲存格式：`sqlite`、`json`、`yaml`；切換前需停服並搬遷資料，不能只改設定 |
| `evacuation-world` | 空白 | 停用或更名時，玩家被移往的世界；空白使用預設世界 |
| `slow-operation-ms` | `200` | 世界操作耗時超過此毫秒數時，後台耗時紀錄改用警告色 |
| `legacy-items` | 903、879 兩筆 | 舊物品編號轉換規則，`to` 為新物品（留空或 `remove` 代表移除），`per-item` 為每個舊物換幾個 |

物品轉換紀錄寫在 `plugins/tokaWorlds/legacy-items.log`，可依此手動還原。

## 生物群系自動修復

轉換自舊版地圖的世界，生物群系常全是海洋。在 config 的 `biome-repair.worlds` 列出世界後，伺服器完全沒有玩家一段時間，就會依地表方塊（水、沙、雪、其他）逐區塊推測並寫回；有人上線立刻暫停，進度記錄在儲存庫，重啟後接續。只處理整個區塊都是同一個「海洋或未設定」的區塊。修復前的舊資料備份在 `plugins/tokaWorlds/biome-repair/<世界>/`，超過 `backup-days` 天自動刪除。`/world biome status｜pause｜resume｜restore <世界>` 查看與控制。

## 調色盤全面掃描

核心讀取區塊時會整理膨脹的調色盤並標記該區塊已改變，但區塊要被存回才會寫進資料庫。在 config 的 `palette-repair.worlds` 列出世界後，伺服器完全沒有玩家 10 秒（`idle-seconds`），就會依列出的順序一個世界接一個世界逐區塊載入、把有改變的區塊存回；有人上線或 TPS 低於 `min-tps`（18）立刻暫停，每秒處理數（預設 32）會依單步耗時自動調節，進度記錄在儲存庫，重啟後接續，每個世界完成後在後台回報改寫數與資料夾大小變化（leveldb 壓縮後才會變小）。**需要含「讀取時整理調色盤」的核心才有效**；舊核心不會標記改變，只會顯示改寫 0 個。被改寫的區塊座標記在 `plugins/tokaWorlds/palette-repair/<世界>/rewritten.log`，不備份區塊內容，整個世界資料夾的備份請自行決定。`/world palette status｜pause｜resume` 查看與控制。

## 疑難排解

- **為什麼 `confirm` 說尚未檢查？** 請先執行 `/world check`，待辦有變動後需重新檢查。
- **更名連動無法通過檢查？** 確認該次更名使用 `--link`，或 `link-on-rename` 為 `true`。住家連動只支援轉接程式認得的 tokaPortal 住家格式。遇到不支援的格式時，需更新轉接程式，或以 `--no-link` 只更名世界。
- **更名後玩家沒有被送回原位？** 世界恢復且服務正常後，可輸入 `/world return`。停用世界成功時不會保留該世界的返回紀錄。
