# API 契约

## 2026-12-11 医生后台账号修改与删除

- 管理端医生账号继续要求admin角色及doctor:account:manage权限，PUT /admin/v1/doctor-accounts/{userId}补充可选username（3～40位字母、数字或下划线）和opsId（当前绑定的后台账号编号）；不传username兼容旧调用，传opsId时必须与当前绑定一致。密码留空不改，启停状态继续沿用0/1，角色和医生资质不通过此接口修改。
- 新增DELETE /admin/v1/doctor-accounts/{userId}?opsId={当前账号编号}。同一医生行锁串行化开通、修改和删除，核对绑定后停用并软删除后台账号、撤销登录、解除绑定；重复删除已解除的绑定返回成功，旧页面不得删除或修改重新开通的新账号。医生资质、小程序账号、问诊、订单、钱包及流水保留，已通过资质的医生删除后台账号后仍在列表显示“未开通”，可重新开通。
- 管理端新增明确删除确认及失败提示，编辑表单可修改登录名，成功后刷新列表。无数据库迁移。

## 2026-12-11 初审异常由管理员处理

- ARTICLE_REVIEW管理员待办包含AI_ERROR、AI_REJECTED和PENDING_ADMIN，点击进入status=REVIEW_REQUIRED的待处理审核集合；该筛选只用于管理端，不修改文章真实状态。
- 小程序将AI_PENDING、AI_REVIEWING、AI_ERROR、AI_REJECTED统一展示为“AI 初审中”，不展示AI失败原因、不提供重新初审按钮；PENDING_ADMIN展示“管理员终审中”。后台真实状态、AI结论及审计日志保留，不将异常自动放行。
- 管理员凭content:news:edit权限可对AI_ERROR和AI_REJECTED重新初审，成功后由既有任务转到PENDING_ADMIN，仍需管理员终审才能公开。管理员最终驳回REJECTED及下架HIDDEN的处理说明继续向用户展示。
- 旧用户POST /api/v1/community/articles/{id}/retry-ai保留路径，但本人调用返回FORBIDDEN及“审核由管理员处理，请等待审核结果”；非本人仍按既有归属检查拒绝，不修改文章、日志或投递任务。无数据库迁移。

## 2026-12-11 发布文章必须填写正文

- 新投稿、修改后提交和草稿发布均要求正文实际文字至少20字，与是否附带图片/视频无关；图片和视频均为选填，仍沿用最多6图和1视频的限制。
- 富文本标记及首尾空白不计入最少字数，服务端强制校验并返回BAD_REQUEST，小程序提前给出同一正文提示。草稿暂存仍可保留未写完的内容，但发布前必须补齐正文；无接口字段或数据库迁移变化。

## 2026-12-11 社区文章正文选区加粗

- 投稿、修改和草稿沿用现有`body`字符串，不新增字段或迁移。旧纯文本原样兼容；新编辑器存在加粗文字或需要转义的HTML字样时生成`<div data-gp-format="bold-v1"><p>正文<strong>加粗文字</strong></p></div>`，换行分为多个p，文本中的HTML字符转义。
- 此格式只允许上述div根、无属性p/strong和已转义文本，不允许链接、图片或任意HTML。配图仍走原鉴权媒体接口。格式正文发布校验的20字下限和文章摘要按可见文字计算，8000字符存储上限仍包含格式标记；格式无效返回BAD_REQUEST。
- 小程序使用原生editor选区加粗，草稿及修改恢复同一格式；详情复用已有rich-text渲染路径。取消全部加粗后重新保存纯文本；正文含HTML字样时仍使用转义包装，避免原文被当作标签。不更改原审核、版本、幂等和可见性规则。
- 格式正文先还原可见文字再送词库和AI审核，避免通过加粗标记拆开词语；管理端审核预览只将受控格式拆为Vue文字/strong节点，不直接执行任意HTML。

## 2026-12-10 设备历史清除与解绑可选删史

- 新增 `POST /api/v1/devices/{id}/history/clear`（C 端登录）：仅本人当前绑定设备；事务内软删该用户+设备下的 `health_vital_record`、`device_sync_vital_sample`、`device_sync_sample`、`device_sync_log`；并软删可归因的九时段设备血糖：`glucose_record` 中 `source_type=设备(3)` 且 `(record_date, node_code)` 出现在该设备 `device_sync_sample`（先查样本 keys 再删主表）；**不修改** 手填/OCR 九时段与饮食等；不解绑、不删设备档案。返回 `{ vitalDeleted, vitalSampleDeleted, glucoseSampleDeleted, syncLogDeleted, glucoseRecordDeleted }`（非负整数）。他人/已解绑设备业务拒绝或 404。
- 扩展 `POST /api/v1/devices/{id}/unbind`：可选 JSON `{ deleteHistory?: boolean }`（缺省/空体=`false`）。`true` 时同事务先执行与 clear 相同的删史，再撤销该设备云授权，最后清空 `user_id`；`false` 时也撤销云授权后解绑。仍仅本人、条件 UPDATE 防并发；档案保留。无库迁移。

## 2026-12-10 删史同步清除可归因九时段设备血糖

- 上条 clear / `unbind(deleteHistory=true)` 补齐：在软删 sync 样本前，按该设备样本的 `(recorded_at 日期, node_code)` 去重集合，软删匹配的设备源 `glucose_record`；手填/OCR 保留。响应增加 `glucoseRecordDeleted`。软删须写齐 `is_deleted/deleted_at/deleted_by`。

## 2026-12-10 体征 trends 支持自然周区间（按日聚合）

- 扩展只读 `GET /api/v1/vitals/trends`：保留 `date` + 可选 `deviceId`；新增可选成对 `startDate`/`endDate`（`yyyy-MM-dd`）。
- 互斥：要么传 `date`（单日日内点），要么成对传 `startDate`+`endDate`；二者不可混用。区间含首尾最多 7 天、`startDate ≤ endDate`、不可晚于今天；非法参数 `40000`。
- 单日行为不变：日内真实点、每指标主源设备、最多 240 点等距抽样、不插值不补零。
- 区间模式：按日聚合，每指标每天最多 1 点；当日在主源设备上取「主源优先，否则最新」有效值；血压带 `secondaryValue`；睡眠仍为小时；`recordedAt` 为当日 `00:00:00`；无样本日不产出点。
- 响应在原 `{ date, selectedDeviceId, metrics }` 上增加可空 `startDate`/`endDate`；单日时 `startDate`/`endDate` 可空或等于 `date`；区间时 `date` 等于 `endDate`。设备归属与空点集规则同单日。无数据库迁移。

## 2026-12-10 举报处理与文章下架联动确认

- POST `/admin/v1/community/reports/{id}/resolve`选择`HIDE_ARTICLE`时，同一事务将目标cms_news标为下架，并将对应社区投稿状态置为HIDDEN，再保存举报结论、处理说明及操作记录；官方文章与社区投稿均支持，无需额外调用文章下架接口。
- 管理端确认框明确提示该动作会立即下架文章，收到成功响应后显示“文章已下架”；失败保留输入，不显示成功或清除待办。不成立及其他处理动作不下架文章。接口、权限和数据库结构不变。

## 2026-12-10 管理员删除各状态问诊求助

- DELETE `/admin/v1/consultations/{id}`继续要求admin角色和`doctor:case:manage`权限，请求体仍为`{version}`。管理员可软删除待接诊、接诊中、已出具问诊单和已结束的求助，不再限制为待接诊；锁定问诊行并核对展示版本，版本过期409、已删除或不存在404。
- 管理员删除只将求助标为删除、递增版本并在同一事务记录ADMIN/DELETE操作；保留原文、接诊医生、图片关联、交流消息、问诊单、订单、余额及资金流水，不触发退款。后续列表和详情按已有删除规则隐藏记录。
- 用户本人仍仅能修改、删除待接诊且尚未分配医生的求助；管理端修改也仍限待接诊。管理端页面分别控制编辑与删除，不再用可编辑条件禁用删除。无DTO或数据库结构变更。

## 2026-12-10 食物属性标签管理（V137）

- **食品库打标**：`GET /admin/v1/foods` 新增可选 `tagCode` 筛选（`EXISTS food_tag_rel`）；`GET/POST/PUT` 的食品对象新增 `tagCodes[]`（按字典 `priority` 升序）与 `tags[]`（`{tagCode,tagName,direction,enabled}`，含已停用标签供灰显）。`POST/PUT /admin/v1/foods` 请求新增 `tagCodes`：`null` 不修改、`[]` 清空、非空全量替换；写入 `food_tag_rel` 时 `source=MANUAL`、`confidence_level=100`。
- **关联删除为物理删除**：`food_tag_rel` 唯一键 `(food_id,tag_code)` 不含 `is_deleted`，取消后重新添加必须物理删除旧行；删除食物同事务清理其全部关联。
- **标签字典管理**（权限复用 `food:library:manage`）：
  - `GET /admin/v1/food-tags?includeDisabled=false`：按 `priority`、`id` 升序返回 `{id,tagCode,tagName,tagGroup,direction,priority,copyTpl,enabled,foodCount,suitabilityTier,suitabilityAdviceText}`。`foodCount` 只统计 `food_nutrition.is_deleted=0` 的食物。
  - `PUT /admin/v1/food-tags/{id}`：可改 `tagName/priority/copyTpl/isEnabled`；`tagCode/tagGroup/direction` 只读，`tagCode` 不一致返回 `BIZ_REJECTED`；`copyTpl` 非空时必须含 `{foodNames}`。保存后同步 `rule_code='TAG_'+tagCode` 的规则 `priority`（最新启用版本）。
  - `POST /admin/v1/food-tags`：`tagCode` 新建后不可改，格式 `^[A-Z][A-Z0-9_]{2,28}$`（`TAG_` 前缀 + 28 位贴合 `rule_code VARCHAR(32)`）；`tagGroup ∈ CARB_QUALITY/SUGAR/FAT_PROTEIN/FIBER`，`direction ∈ RISK/NEUTRAL/POSITIVE`；默认 `isEnabled=false`；可选 `suitabilityTier/suitabilityAdviceText` 同事务写规则。
  - `DELETE /admin/v1/food-tags/{id}`：内置 6 个编码（`ADDED_SUGAR/REFINED_CARB/HIGH_STARCH_VEG/FRIED/HIGH_FAT_PROTEIN/FIBER`）禁止删除，只能停用；仍有食物引用时拒绝；删除时同步停用 `TAG_<code>` 规则。
  - `PUT /admin/v1/food-tags/{id}/suitability`：请求 `{tier,adviceText}`；`tier=null` 停用对应规则，非空则 upsert 到最新启用规则版本（无启用版本时拒绝）。
- **启用约束**：新建 `direction=RISK` 标签必须配置适食档位才能启用；`NEUTRAL/POSITIVE` 可只做归因（`suitabilityTier=null`）；内置 6 个不受限。
- **派生与展示读字典**：标签派生只保留 `food_tag.is_enabled=1` 的关联并按 `priority` 排序；标签展示名、归因顺序、`drivers[].copyText` 均以 `food_tag` 为准（`copy_tpl` 的 `{foodNames}` 替换为命中成分名）。停用标签不回溯历史：`analysis_tier/advice_tier/advice_text` 为快照，历史归因仍按 `tag_codes` 快照计算。
- **迁移 V137**：清理 `food_tag_rel` 历史软删行并新增 `tag_code` 格式 CHECK；`food_tag_rel` 无软删语义，后续写入一律物理删除。

## 2026-12-09 问诊求助编辑、删除与管理

- 用户新增鉴权PUT `/api/v1/consultations/{id}`：请求为 `{title,topic,symptoms,glucoseNote,medicationNote,anonymous,imageMediaIds,version}`；仅本人、未删除、WAITING且尚未接诊的求助可修改。字段约束与发布一致，图片仅接受该患者本人上传的合法问诊图片。
- 用户新增DELETE `/api/v1/consultations/{id}`，JSON体`{version}`。仅本人待接诊可删除，使用软删除，事务内记录操作者与动作；不物理删除图片、医生记录、订单或资金流水。
- 详情CaseView新增`version/canEdit/canDelete`，版本作为Long字符串序列化；编辑/删除均锁定问诊行并校验版本。医生同时接诊或其它页面已修改返回409，保留客户端草稿；非本人404，已删除404，已接诊409。
- 管理端新增GET `/admin/v1/consultations?status?&keyword?&pageNum&pageSize`及GET `/{id}`、PUT `/{id}`、DELETE `/{id}`、GET `/topics`；必须同时具有admin角色和`doctor:case:manage`权限。列表返回分页ConsultationRow摘要；详情返回`{request:ConsultationRow,imageMediaIds}`。管理端修改仅限待接诊，删除按2026-12-10规则支持各状态，不修改医生问诊单、接诊归属或订单。
- 新增V134：求助软删除及更新时间字段、操作记录表和医生管理下“问诊管理”菜单。列表、详情、编辑、接诊均排除软删除记录；并发删除与接诊共享同一问诊行锁。

## 2026-12-08 餐食两层营养展示（食材营养卡 + 菜品成分）

- **只增字段**：`POST /api/v1/meal-analysis` 与 `GET /api/v1/meal-records?recordDate=` 的每餐对象新增 `composition`；既有 `items[]`、`carbsG`、`caloriesKcal`、`analysis`、`attribution`、`warnings`、`needsConfirmation` 语义不变。
- **`composition` 结构**：
  - `ingredientCards[]`：第一层，食材属性，每 100g，同食材只出现一次。字段 `key`（优先 `ingredient_key`，AI 估算行退化为 `N:名称#分类`）、`foodName`、`categoryCode`、`carbsPer100g`、`caloriesPer100g`、`giValue`、`nutritionSource`、`libraryStatus`、`tagCodes`、`tags`；不含菜名与克重。
  - `dishes[]`：第二层，按 `dish_name` 归组。字段 `dishKey`、`dishName`、`cookMethod`、`ingredients[]`（`foodName`、`role`、`weightG`、`carbsG`、`caloriesKcal`、`carbsPer100g`、`caloriesPer100g`、`ingredientKey`）、`totals`、`oil`、`estimatedTotals`、`dilutedByWater`、`note`、`partial`。
  - 整餐级：`estimatedCarbsG`、`estimatedCaloriesKcal`、`partial`、`adjustRuleVersion`、`note`。
- **口径**：`totals` 只累加食材；`oil` 为按做法估算的烹调油（`type=COOKING_OIL`、`estimated=true`、碳水 0）；`estimatedTotals` 只把油计入 `caloriesKcal`，`weightG` 仍只算食材；已保存的 `meal_record.carbs_g` / `meal_food_item.carbs_g|calories_kcal` 不因油改变。
- **做法规则**：迁移 `V130__meal_composition.sql` 新增 `meal_cook_adjust_rule`（炒 8g、煎 6g、炸 12g、烤 3g；蒸/煮/炖只提示含水）；规则表不可用时后端回退内置默认表，接口不失败。
- **识别去重**：改为「食物名 + 菜品名」去重；同一道菜内同食材只留一条，不同菜品用到同一食材分别保留（`鸡蛋羹` 的鸡蛋与 `韭菜鸡蛋` 的鸡蛋各一条）。prompt 同步调整。
- **每 100g 快照**：`meal_food_item` 新增 `carbs_per_100g` / `calories_per_100g`；历史行为 `NULL`，读路径按 `carbs_g/weight_g×100` 反算。
- **边界**：`composition` 只服务展示，不参与适食判定；`dilutedByWater` 只给提示不给水量克数；同名菜品会合并（无 occurrence 标识）。
- **`foodsText` 去重**：同一食材可跨菜品出现（鸡蛋 → 鸡蛋羹 + 韭菜鸡蛋），保存简述按 foodName 去重，避免历史列表重复展示；缺省兜底同样去重。

## 2026-12-08 今日指标折线图轮播

- 新增只读 `GET /api/v1/vitals/trends?date=yyyy-MM-dd&deviceId?`，需要用户登录。只查询当前用户指定日期的有效记录；指定设备时必须属于当前用户，设备无当日数据时返回空点集，不回退到其他设备。
- 返回 `{ date, selectedDeviceId, metrics:[{ metricType, unit, deviceId, deviceName, sampleCount, points:[{ recordedAt, value, secondaryValue }] }] }`，指标固定为HR/SLEEP/SPO2/BP/WEIGHT；血糖继续使用现有九时段与设备日查询。
- 每个指标独立选择当日主源设备（没有主源标记时取最新记录的设备），该指标的整条线仅使用此设备的数据，避免混接不同设备。测量点按时间、记录ID升序；每条最多240个真实点，过密时等距取样并保留首尾，`sampleCount`仍为原有效样本数。
- 单位：心率bpm、睡眠h（原分钟换算）、血氧%、血压mmHg、体重kg；血压value为收缩压、secondaryValue为舒张压，其他指标secondaryValue为空。空数据不补零，单点仅展示点。
- 前端图表区域支持血糖及五类体征的手动左右切换、4秒自动轮播；触摸与切换动画期间暂停，结束后重新等待4秒。提醒、设备选择、详情页、后台及账号/日期变化期间停止或重置；“查看全部指标”切换至原有体征汇总界面。无数据库迁移。

## 2026-12-07 多体征与血糖按设备切换（合入独立仓）

- **主页不变**：记录页九时段仍只读 `glucose_record`（全设备最后一次成功同步覆盖写入）；不改 `(user_id, record_date, node_code)` 唯一键。
- **新只读**：`GET /api/v1/glucose/device-day?date=yyyy-MM-dd&deviceId?`
  - `deviceId` 空：`nodes` 来自当日 `glucose_record`；`deviceOptions` 为当日在 `device_sync_sample` 有血糖快照的设备。
  - `deviceId` 有值：从该设备当日快照按 `node_code` 取最新一条；无样本 `nodes=[]`；所选设备不在可选列表时回退最新汇览。
  - 返回 `{ date, selectedDeviceId, source: LATEST|DEVICE_SYNC, deviceOptions:[{ deviceId, deviceName, deviceCategory }], nodes:[{ nodeCode, glucoseValue, recordedAt }], overview:{ completed, avg } }`。
- **扩展**：`GET /api/v1/glucose-records/summary` 增加可选 `deviceId`；有值时周曲线实测点/相关日历热力中的实测部分按该设备 `device_sync_sample` 聚合；正餐/预测仍走原 meal 逻辑；空则行为与现网一致。
- **索引**：迁移 `V123__device_sync_sample_user_device_time_idx.sql` 增加 `(user_id, device_id, recorded_at)`。
- **新表**：`health_vital_record`、`device_sync_vital_sample`；迁移 `V122__health_vital_and_sync_sample.sql`。
- **metricType 闭集**：`BP` / `HR` / `SPO2` / `WEIGHT` / `SLEEP`。
- **主源规则**：同用户同 `record_date` 同 `metricType` 取「更新且字段完整」一条为 `isPrimary=true`；备源保留在按设备明细中。
- **C 端只读**：
  - `GET /api/v1/vitals/summary?date=yyyy-MM-dd&deviceId?`：记录页第 2 屏；`deviceId` 空=主源汇览，有值=该设备当日最新各指标。返回 `{ date, selectedDeviceId, devices, metrics }`；无数据 `metrics=[]`。手填记录 `provider=MANUAL`、`deviceId` 空，汇览中 `deviceName` 为「手动录入」。
  - `GET /api/v1/vitals/day?date=yyyy-MM-dd&deviceCategory?&deviceId?`：统计页「设备类型」；**CGM/BGM 不进本接口**。返回含 `deviceOptions` / `overview` / `devices[].fields`。
- **C 端手填写入**（2026-12-11）：`POST /api/v1/vitals`（登录）。Body：`{ metricType, recordedAt, clientRequestId?, systolic?, diastolic?, hrBpm?, spo2Pct?, weightKg?, bmi?, bodyFatPct?, sleepTotalMin?, sleepDeepMin?, sleepRemMin?, sleepLightMin?, sleepAwakeMin? }`。`metricType` 闭集同表；`recordedAt` 为本地业务时刻（`yyyy-MM-dd'T'HH:mm:ss`），不得晚于当前时刻超过 2 分钟、不得早于 366 天前。按指标校验必填字段与合理区间；`provider` 固定 `MANUAL`，`deviceId` 空；`externalId` 优先 `manual:{clientRequestId}`（同用户同指标幂等返回已有行），否则服务端生成。成功返回与 summary 单条同形的 `SummaryMetric`；写入后参与当日主源选举。可选 `X-Idempotency-Key` 与 `clientRequestId` 等价。不写 `device_sync_vital_sample`。
- **cloud-pull 扩展**：`POST /api/v1/devices/cloud-pull` 在原有血糖拉取后追加华为多指标；响应只增 `vitalSampleCount` / `vitalCreatedCount`（无数据为 0）。
- **管理端只读**：`GET /admin/v1/devices/{id}/sync-logs/{logId}/vital-samples` → `{ syncedAt, sampleCount, points:[...] }`；旧流水无快照时 `points=[]`。

## 2026-12-02 支付宝回调验签参数兼容修复

- 统一支付通知继续以只读Map保存原始表单；支付宝SDK的 `rsaCheckV1` 内部会移除sign和sign_type，渠道网关仅向SDK传入可修改副本，防止UnsupportedOperationException并保留原始通知快照。
- 验签算法、密钥配置、通知对账、订单行锁和幂等入账规则不变；无数据库迁移。回归覆盖真实SDK处理只读通知、重复验签、完整回调链路及篡改金额拒绝入账。

## 2026-12-02 支付宝回调处理结果日志

- 回调HTTP协议不变：`POST /api/v1/payments/alipay/sandbox/notify` 返回200，正文严格为 `success` 或 `failure`。增加 `stage=NOTIFY` 日志，以订单号及requestId关联，记录通知校验是否通过、统一交易状态及处理成功/失败；失败标明VERIFY（验签及通知校验）或SETTLE（订单对账及入账）阶段。
- `stage=NOTIFY_ACK` 明确记录即将返回的响应正文，并与业务日志共享requestId；重复通知处理成功属于幂等确认，不代表重复增加余额。只有服务端业务日志能够确认验证和处理结果，HTTP200及7字节长度不能单独作为成功证据。
- 验签前标识符限制格式和长度；不记录完整通知参数、签名、账户、密钥或异常正文。功能需部署同版后端后生效，无数据库迁移。

## 2026-12-02 用户管理查看充值记录

- 新增只读 `GET /admin/v1/users/{id}/recharge-orders`，沿用 `user:manage` 权限；普通用户身份和无此权限的后台账号不能查询。按路径中的用户ID精确限定订单，不接受通过额外userId参数扩大查询范围。
- 参数 `pageNum/pageSize/status` 沿用钱包订单查询约定，状态可选 `PENDING/PAID/CLOSED/REFUNDING/REFUNDED`，未传查询全部；分页每页最多50条。按创建时间、订单ID倒序，返回 `ApiResponse<PageResult<WalletDtos.Order>>`，响应 `Cache-Control: no-store`。
- 展示订单号、充值金额（分）、状态、创建/支付/到账/关闭时间及该笔已支付订单的 `balanceAfterCents`（分）。余额来自同用户同订单的历史流水，不使用当前余额替代，缺失或未支付返回null。存在但无充值的用户返回空页，不存在的用户404；注销用户的留存财务记录仍可只读查看。
- 管理端用户列表新增“充值记录”列，抽屉按对应用户查询，支持状态筛选、分页和刷新。只读取已保存的订单，不触发支付、查单、关单或余额变更，不返回付款链接、签名、商家密钥或支付账号。
- 无数据库迁移，不增加独立菜单，不修改现有用户端订单与支付接口。

## 2026-12-01 充值订单过期核对与关单

- 新增鉴权 `POST /api/v1/wallet/recharge-orders/refresh-expired`，仅核对本人已过期且仍为PENDING的充值单，每次最多5笔，返回 `{checked,unresolved}`；unresolved表示仍有过期订单待核实，客户端展示提示并允许再次刷新，不能据过期时间自行伪造已关闭。
- 打开充值订单列表时先请求上述核对接口，再按最新状态分页/筛选；打开充值详情时调用既有refresh接口确认最新结果。核对异常时仍可读取已有订单，提示支付状态待核实。
- 单笔主动查单先确认付款结果；已成功按原事务幂等入账；已过期未付订单调用支付宝关单。渠道确认已关闭或明确查无交易后，在订单行锁内再次检查状态和有效期再关闭本地订单；关单遇到状态变化则重新查单，未知结果保留待支付。网络调用保持在数据库事务之外。
- 无数据库迁移；支付回调、金额/商户核对、余额和流水事务保持原规则。

## 2026-12-01 管理端账号注销管理（只读 + 唯一可逆动作）

- `GET /admin/v1/users` 新增可选 `cancelState=recoverable|expired`，大小写不敏感、空值视为未筛选，其它值 400。`recoverable` = `account_status=4` 且存在活跃凭据（`status IN (0,1)`）且 `isolate_until > now`；`expired` 为同一条件但 `isolate_until <= now`。用 `EXISTS` 子查询实现，分页 `total` 与当前页同一口径。
- `accountStatus` 缺省（前端「全部」）时默认排除 `account_status=3`（已注销墓碑账号）；显式传 `accountStatus=3` 才返回。后端状态机、7 天冷静期、Worker 清理时机与安全边际均未改动。
- `GET /admin/v1/users` 与 `GET /admin/v1/users/{id}` 的 `UserItem` 新增 `cancelReasonCode`（1 不再使用 / 2 隐私 / 3 体验 / 4 其他）、`cancelVerifyChannel`（1 短信 / 2 邮箱 / 3 微信），取自活跃凭据，无则 `null`；新增 `cancelExecutedAt`（ISO `LocalDateTime`），**仅详情接口、已注销(3)账号**返回，列表恒为 `null`。
- 新增只读 `GET /admin/v1/users/{id}/cancellation`，权限 `user:manage`，返回 `current`（当前活跃凭据，无则 `null`）、`history` 与 `logs`（各取最近 20 条，倒序）。时间戳统一 epoch 毫秒：`requestedAt` / `isolateUntil` / `purgeEligibleAt` / `recoveredAt` / `executedAt` / `createdAt`；与列表/详情的 ISO 字段分开处理，不混用。`logs[].operatorType` 为字符串 `USER`/`ADMIN`/`SYSTEM`，`actionType` 含 `SYSTEM_ABORT`。已注销账号的申请原因取 `history` 中最近一条终态记录，而不是 `UserItem.cancelReasonCode`。
- `POST /admin/v1/users/{id}/cancellation/recover` 的 `remark` 由选填收紧为**必填 8–200 字**（trim 后计数，`@NotBlank` + `@Size` + 服务端二次校验），仍只写入 `user_cancel_logs`（`ADMIN_RECOVER`）。
- 权限不变：列表/详情/注销记录/注销信息为 `user:manage`，取消注销为 `user:cancel:recover`。不新增强制注销、立即清理、删除用户、修改注销原因等任何写接口。
- 迁移 `V104__user_cancel_logs_allow_system_abort.sql`：`user_cancel_logs.chk_ucl_action` 补上 `SYSTEM_ABORT`。V95 建表时漏了该值，而 Worker 的「到期执行时资产仍未结清」中止分支会写它——写入处 catch 了异常，所以账号回滚到 `pre_status` 仍然正确，但审计被 CHECK 拦下、事后无法追溯「谁撤销了注销」。纯约束放宽，不改数据、不改状态机，已有四类事件不受影响。

## 2026-12-01 管理端健康档案只读字段补全

- `GET /admin/v1/users` 与 `GET /admin/v1/users/{id}` 的 `age` 改为服务端派生：按 `user_health.birth_date` 实时计算周岁，无生日回退库中 `age`，两者皆无返回 `null`。字段名与结构不变，管理端按可空展示（`null` 显示 `—`，不再回落 `0`）。
- `GET /admin/v1/users/{id}/archive` 的 `profile` 新增 `birthDate`（ISO 字符串，仅年月精度补 `-01`）、`birthPrecision`（0 年月 / 1 年月日）、`bloodType`（0 未知 / 1 A / 2 B / 3 AB / 4 O）、`bloodTypeText`（服务端派生）、`residence`、`occupation`；`owner` 新增 `gender`（0 未填写 / 1 男 / 2 女，取自 `user_profile.gender`）与 `genderText`（服务端派生）。口径与 `GET /api/v1/users/me` 一致，未填写返回 `null`。
- 全部只读：不新增写接口、不新增权限点。权限仍为 `user:manage`（列表/详情）与 `health:archive:view`（档案）。`UserItem` 不新增生日/血型字段，避免列表载荷膨胀。
- 年龄统一由 `AgeCalculator.resolveAge(birthDate, age)` 派生，`HealthProfileServiceImpl` 与 `AdminUserService` 共用；血型文案共用 `ProfileHealthConstant.bloodTypeText`。
- 验收：有生日账号年龄与 C 端一致且跨年自动更新；无生日回退旧 `age`；两者皆无为 `null`。
## 2026-11-30 反馈关联设备名称展示

- `GET /admin/v1/feedbacks` 的记录增加可空 `deviceName`，按当前页反馈批量查询关联设备名称；仅返回仍归该反馈提交人所有且未删除的设备，不增加按行查询或额外客户端请求。
- 管理端分别展示“关联设备”和“设备说明”。有名称时显示名称（如“模拟血糖仪”）；有设备ID但名称不可用时显示“已绑定设备 #ID”；无设备ID但有设备说明时显示“未绑定或其他设备”；普通反馈无设备字段时显示横线。
- `deviceName` 为当前可查询的设备名称，不从用户填写的品牌、型号推断；既有设备ID、说明、提交与回复接口保持不变，无数据库迁移。

## 2026-11-27 健康档案统一病例列表

- 健康档案保留基础资料，将近期控糖小结和血糖历史替换为病例列表。新增鉴权GET `/api/v1/health-records?source=ALL|MINI|HOSPITAL&pageNum=1&pageSize=10`，返回PageResult。仅本人发布且doctor_user_id非空的小程序问诊参与列表；未接诊求助不显示。医院病例仅本人可见，两类在SQL分页前UNION ALL合并，按occurredAt倒序、source及id稳定排序。小程序问诊取接诊时间（历史缺失时回退发布时间），医院取本人确认的就诊日期零点；上传时间不取代就诊日期。
- 列表字段`{id:string,source,title,occurredAt,hospital,doctorName,status,preview}`；MINI条目不返回问诊单正文或绕过付款权限，点击仍走现有问诊详情。HOSPITAL条目为本人的医院记录。
- 新增媒体类型HOSPITAL_RECORD=10，图片上限5MB，沿用“获取凭证→PUT上传→登记”。媒体登记返回鉴权相对路径`/api/v1/health-record-media/{mediaId}`，仅当前文件所有者可读取；不暴露桶地址。注销删除医院文字和图片。
- POST `/api/v1/health-records/hospital/recognitions`请求`{mediaId:string}`，仅识别本人的类型10图片，返回草稿`{mediaId,title,hospital,doctorName,visitDate:null|YYYY-MM-DD,recordText,notice}`。复用已配置的CHAT_IMAGE视觉模型，使用独立的医院单据转写系统提示词；只转写已有文字，不补诊断、药名或剂量。识别不会创建病例、问诊或订单；识别失败保留图片，支持手动填写。
- POST `/api/v1/health-records/hospital`请求`{clientRequestId,mediaId,title,hospital,doctorName,visitDate,recordText}`，必须由用户核对确认后提交；标题1～80字，医院≤120、医生≤50、正文1～12000，日期为1900年至今天。本人行锁和(user_id,client_request_id)唯一约束保障重试幂等，相同编号不同内容409。返回医院详情。GET `/api/v1/health-records/hospital/{id}`仅返回本人详情`{id,title,hospital,doctorName,visitDate,recordText,mediaId,imagePath}`，越权或缺失统一404；所有JSON响应沿用ApiResponse/no-store。
- 新增V102医院病例表及媒体类型CHECK，不修改旧问诊和钱包数据。医院病例为个人档案，不发布到求助广场，也不自动生成医疗意见。

## 2026-11-26 医生认证结果全局提醒

- GET `/api/v1/community/information/summary`追加`doctorReviews`（0或1）和可空`doctorReview {version:string,status,reviewedAt}`，并计入total。仅本人当前有效审核结果APPROVED/REJECTED/DISABLED且有reviewedAt、当前版本未读时返回；不含资质、执业证、审核员及审核备注。PENDING无提醒。
- 新增鉴权PUT `/api/v1/consultation-doctors/me/review/read`，请求`{version}`。只按登录用户读取并锁定医生记录，校验展示版本与当前审核版本一致后保存已读；新版本409且不误清提醒，重复已读幂等。不能传用户ID代他人标记。
- 用户提醒类别已读增加DOCTOR_REVIEW，顶部全部已读覆盖认证结果；批量已读先取版本再按该版本条件插入，晚到的新审核不被旧操作清除。
- 小程序纳入全局未读、问诊Tab角标、顶部认证结果提醒与记录页“提醒与回复”，点击直达医生工作台；只有审核结果渲染完成后才标该版本已读，也可手动标记。采用现有5秒汇总轮询，同一结果不反复弹窗；换账号清空状态并丢弃旧请求。
- `R__doctor_review_notification_reads.sql`建立独立按用户/审核版本的已读表，不改审核和钱包数据；既有已审核记录首次视为未读，查看后消除。

## 2026-11-26 求助广场组合筛选

- GET `/api/v1/consultations`增加可选`status`，空值表示全部；仅接受`WAITING`、`IN_PROGRESS`、`REPORT_READY`、`CLOSED`，非法值400。普通已登录用户也可按公开问诊状态筛选；等待医生要求WAITING且doctor_user_id为空，不扩大正文或问诊单访问权限。
- 发布人使用原参数：全部为mine=false/hideMine=false，本人为mine=true，其他人为hideMine=true。可与status、topic组合；本人身份只取登录上下文，不接受查询参数指定用户。状态、归属、分类在SQL分页前过滤，列表和总数复用同一条件。
- 已审核通过医生的筛选面板追加“我的接诊”，使用原`assigned=true`且mine/hideMine=false，可叠加status和topic；仅返回doctor_user_id为当前登录用户的问诊。后端沿用已认证医生校验，不由前端传医生ID。面板分组统一称“求助范围”；普通、待审、未通过和停用医生不显示此选项。每次重置加载及返回页面复核医生身份，身份失效后清除我的接诊筛选；换账号立即隐藏，迟到身份响应不得恢复。
- 兼容既有mine/assigned和医生专用unclaimedOnly；unclaimedOnly原权限与范围校验保留，与非WAITING状态同时指定时400。既有客户端不传status时行为不变。
- 小程序将“隐藏我的求助”替换为右侧“筛选”按钮，弹出发布人和状态两组单选；提供重置/确定。仅确定后请求，切换条件重置分页，翻页/下拉/详情返回保留条件，换账号清空；迟到响应不能覆盖新条件。取消面板不改变已应用筛选。原医生“全部求助/未接诊”独立行合并入面板。

## 2026-11-24 求助广场健康标签选择

- 新增鉴权 GET `/api/v1/consultations/topics`，返回启用分类数组 `{code,name,groupName,sortNo}`，按 sortNo、code 排序；沿用 ApiResponse 和 no-store。
- 求助发布和列表筛选的 topic 仍是单个分类编码，保留 GLUCOSE、DIET、MEDICATION、CHECKUP 及历史数据。新增分类来自 consultation_topic 字典，编码限大写字母起始、字母数字下划线、最多16位；新发布和筛选仅接受启用分类。相同请求编号的历史重试仍先核对原内容。
- CaseView 追加 topicName，历史停用分类仍展示原名称。权限、分页、隐藏本人及医生未接诊筛选不变。
- V94 新增分类字典，预置30个血糖、饮食、用药复查、生活管理标签，将原四类 CHECK 替换成分类字典外键。
- 小程序增加“常用标签＋全部标签”选择页，支持搜索、选中筛选、增减及恢复常用标签；发布求助共用目录，单选分类。常用设置按 API 环境及用户 communityKey 保存在本机。目录加载失败显示重试，不将新分类映射成旧分类；修改字典的名称、启用状态或排序后刷新生效。


## 2026-11-19 餐食记录改版 V2（移除血糖预测，新增适食分析）

> 状态：**契约先行，尚未实现**。分阶段实现见 `.trae/documents/plans/2026-11-18-餐食模块改版方案.md` 第 7 节；字段细节以该方案 3.1–3.6 为准，本节只锁定对外字段、判定口径与错误码。
> 原则：血糖记录的主流程、字段、接口**不做任何改动**；餐食与血糖的关联一律按业务键只读派生（`user_id + record_date + node_code`），不加外键、不回填历史。

### 新接口：适食分析预览 `POST /api/v1/meal-suitability/preview`

只读 `food_nutrition` / `food_category` 两张表做明细归一化，**不写库、不调用大模型、不读血糖**；同一输入 + 同一 `ruleVersion` 结果稳定。
（2026-11-19 起：原描述「纯规则计算、不读库」已不适用，自阶段 2b-1 起 preview 先经 `MealNutritionResolver` 只读归一化再判定。）

- 请求：`nodeCode`、可选 `ruleVersion`、`items[]`（`foodId`、`libraryFoodId`、`foodName`、`categoryCode`、`weightG`、`carbsG`、`caloriesKcal`、`giValue`、`nutritionSource`、`confidence`、`userCorrected`）。
- 归一化（与保存共用同一 `MealNutritionResolver`，取行规则同 `pickBest`：上架优先 → 分类精确 → id 升序）：preview 为**客户端值优先**，只补客户端未给（`null`）的 `libraryFoodId` / `categoryCode` / `giValue` / `nutritionSource`，不覆盖已给值；保存路径反过来以库值覆盖客户端值。
- 悬空引用（有意行为，非遗漏）：preview / save 提交的 `libraryFoodId` 在 `food_nutrition` 中不存在时，返回的 `libraryFoodId` 为 `null`，`libraryStatus=UNRESOLVED`；不允许保留指向不存在条目的引用。
- 响应：`tier`（`LOW|MODERATE|HIGH|UNKNOWN`）、`tierLabel`、`ruleVersion`、`worstRuleCode`、`items[]`、`disclaimer`。`items[]` 字段：`foodId`、`foodName`、`tier`、`tierLabel`、`adviceText`、`ruleCode`、`categoryCode`、`giValue`、`libraryStatus`（`AVAILABLE|PENDING_REVIEW|UNRESOLVED`）、`nutritionSource`（`LIBRARY|AI_ESTIMATE|MANUAL|UNKNOWN`）。
- `adviceText`：规则级单项建议（`food_suitability_rule.advice_text`，不含食物名，V92 起提供）；规则未配置时按档位兜底（LOW/MODERATE/HIGH 通用文案），`UNKNOWN` 固定为「信息不足，建议补充重量或改用食品库食物」，前端保证始终有值可展示。
- **`items[]` 是归一化后的明细**：其中 `categoryCode` / `giValue` / `nutritionSource` 可能由服务端从营养库补全（例如客户端没传 GI 时补成库内值），它与本次判定实际使用的值完全一致；前端展示与计算依据必须一致，不得再展示请求原始值。`totalCarbsG` / `totalCaloriesKcal` / `summary` 等汇总字段随 2b-2 落地，当前阶段不返回。
- 判定口径：GI 缺失但分类可用 → 按分类兜底并标 `giSource=CATEGORY_FALLBACK`；分类与营养值均缺失 → `UNKNOWN`，不猜测；整餐取最差项。
- 文案边界：只输出「升糖负担较低/中等/较高」，禁止「适合/不适合食用」「可以放心吃」「会导致血糖升高 X」等绝对结论。
- 2026-12-08 起响应**新增** `advices[]`、`structures[]`、`context` 三个顶层字段（饮食建议三层化的 L2/L3），`items[]` / `tier` / `attribution` / `disclaimer` 语义不变。字段与口径见本文末尾「饮食建议三层化（V130）」。

**验收用例表（2026-11-19 2b-1 运行时实测口径，逐条对照 1a 原始清单）**

| # | 请求要点 | 期望 |
|---|---|---|
| 1 | 米饭（`categoryCode=1`，不传 GI）+ 西兰花（`categoryCode=3`） | `tier=HIGH`、`worstRuleCode=GI_HIGH_70`（库内米饭 `gi=83.2` 补全后触发） |
| 2 | 米饭（`categoryCode=1`，`giValue=75`） | `tier=HIGH`、`worstRuleCode=GI_HIGH_70` |
| 3 | 牛奶（`categoryCode=5`，不传 GI） | `tier=UNKNOWN`（无奶类规则；库内 `gi=39` 不触发 GI 覆盖） |
| 4 | `items=[]` | HTTP 400，`code=40000`（参数校验：items 不能为空） |
| 5 | `ruleVersion="not-exists"` | HTTP 400，`code=40001`（业务拒绝：规则版本不存在或未启用） |

### 变更：识别 `POST /api/v1/meal-analysis`

请求不变（`mediaId`、`nodeCode`、`foodText`）。响应**新增** `items[].needsConfirmation:boolean` 与 `needsConfirmation:boolean`（服务端计算，前端不得自行推断），判定三条：`confidence < ai.meal.low-confidence-threshold`（默认 70）、`libraryStatus=UNRESOLVED`、`libraryStatus=PENDING_REVIEW`，任一明细成立即整餐为 `true`；明细为空时整餐恒为 `true`。

> 2026-11-19 起（阶段 2b-3b1）响应**新增** `analysisToken:string|null`：识别快照令牌，有效期 **30 分钟**。快照写入失败时返回 `null`，**识别本身不受影响**；幂等重放返回与首次相同的令牌，且不会重建快照（超过 30 分钟后重放拿到的令牌已失效）。
> 2026-11-20 起（阶段 2b-3b2）保存侧开始消费该令牌。**令牌是媒体级溯源，不证明逐条明细**：它只能证明「本次保存引用了这张照片在 TTL 内的一次识别」，用户换食物后匹配不上的明细不会被追溯，后续营养分析一律以落库的 `meal_food_item` 明细为准，不得拿 token 反推明细来源。前端必须与 2b-3b2 同版发布后才可透传该字段（3b1 期间仅后端准备，前端不得提前接入）。

> 2026-11-19 收敛说明：原定义的「`weightG` 缺失或 ≤0、每 100g 碳水/热量缺失、分类缺失或无法映射」三项**不再计入** `needsConfirmation`，改由 `warnings` 覆盖。原因：`needsConfirmation` 只表达"请确认这条食物识别得对不对"，补重量/补营养属于"补数据"，两类动作在前端是不同交互，混在一个布尔里会让用户不知道要做什么。
> 幂等重放时服务端按当次阈值与明细**重算**该字段，不信任缓存中的旧值。
> 响应本就不含 `predictNow/predictSuggest/suggestText`，本次不删任何字段。

### 变更：保存 `POST /api/v1/meal-records`

- 请求新增：`clientVersion`、`ruleVersion`、`confirmLowConfidence`；`items[]` 新增 `libraryFoodId`、`categoryCode`、`giValue`、`nutritionSource`、`confidence`、`userCorrected`。
- 请求新增 `analysisToken`（≤64 字符）：识别响应原样回传。服务端读取 `meal:analysis:snap:{userId}:{token}` 并用快照做低置信拦截；**每次保存都必须显式表态**，同一令牌不沿用上一次的 `confirmLowConfidence=true`（快照是只读证据，不记录"已确认"状态）。
- 低置信拦截（仅当快照通过 `userId + mediaId` 双校验时生效）：命中「快照 `confidence < 70`」或「`libraryStatus != AVAILABLE`」的明细，若 `confirmLowConfidence != true` 则返回 HTTP 400 / `code=40001`，`message` 为 `存在未确认的低置信项：#2 米饭、#5 杂粮饭，请确认后重试`（`#n` 是请求 `items` 的 1-based 下标）。`ApiResponse` 结构不变。
- 排除项：手输明细（`foodId` 与 `libraryFoodId` 均为空）与 `userCorrected=true` 的明细不参与拦截，只记服务端 WARN；手输名称被营养库匹配成库内条目后不再视为手输。换食物导致无法与快照配对的明细按「无证据」放行，同样不拦截。
- 降级（按「无 token」处理，不拒绝保存）：token 缺失/超长、快照已过期、Redis 异常、快照 `userId` 或 `mediaId` 与本次请求不一致。此时不写 `analysis_token`，低置信判定退回保存时归一化出的 `library_status`（旧客户端无确认交互，只 WARN 不拦截）。
- 落库：`meal_record.analysis_token` 仅在快照校验通过时写入，否则为 `null`；`meal_food_item.library_status` 命中快照时以**识别那一刻**的状态为准（避免运营中途下架导致"什么都没改却存不进去"），未命中则写保存时归一化结果。`analysis_token` 是媒体级溯源，不证明逐条明细。
- 请求移除：`predictNow`、`predictSuggest`、`suggestText`、`algorithmVersion`、`recommendationStatus`（旧客户端继续携带已被忽略，实测确认不会报错）。
- 服务端以 canonical 明细重新汇总根级 `carbsG`；分析快照落库（`analysis_tier`、`analysis_summary`、`analysis_rule_version` 等）。
- 保存语义：同日同餐点**覆盖写入**，不返回 409；主记录与明细同事务提交，分析在提交后以独立事务计算并**同步返回**；分析失败不影响保存结果，只把 `analysisStatus` 置 `FAILED`（HTTP 200 / `code=0`）。
- 兼容：`clientVersion < 2.0` 或未携带时走 legacy 分支，不校验 `confirmLowConfidence`，手输项按 `MANUAL` 处理，分析可为 `UNKNOWN` 但不阻断保存。
- 响应新增：`analysisStatus`（`PENDING|READY|FAILED`，对应 `analysis_status` 0/1/2）、`ruleVersionChanged`（保存前后规则版本变化，首次分析为 `false`）、`analysis{tier,tierLabel,summary,ruleVersion,items[].{foodName,tier,ruleCode,advice}}`（`FAILED` 时为 `null`）。

### 变更：查询 `GET /api/v1/meal-records?recordDate=`

每餐对象新增 `analysisStatus`（`PENDING|READY|FAILED`，历史记录为 `null`）、`analysis{tier,tierLabel,summary,ruleVersion,items}`（`items` 只含已生成单项结论的明细，附单项建议文案 `advice`；未分析或失败时为 `null`）与只读 `glucoseContext{before,after,delta}`（来自 `glucose_record` 该餐对应的 `before_*`/`after_*` 两个节点，`delta=after-before` 可为负；任一侧缺失则该侧及 `delta` 为 `null`，两侧都缺失时 `glucoseContext` 为 `null`）。明细新增 `libraryFoodId`、`categoryCode`、`giValue`、`giSource`、`nutritionSource`、`confidence`、`userCorrected`、`portionRatio`、`adviceTier`、`adviceReasonCode`、`adviceText`。不新增 `GET /meal-records/{id}`，历史详情复用按日查询。

### 下线：`POST /api/v1/predictions/meal-glucose`

返回 **HTTP 410 + `code=41000`**（新增 `ErrorCode.FEATURE_REMOVED`），仅返回下线提示，保留 2 个版本过渡期；前端遇到 410 隐藏预测入口、不弹错误。过渡期结束后删除该路由与 `prediction/**`。

### 错误码

| 场景 | HTTP | code |
| --- | --- | --- |
| 低置信项未确认 / 非餐点节点 | 400 | 40001 |
| 图片不属于当前用户 / 餐食记录不存在 | 404 | 40400 |
| 同日同餐重复保存 | 200 | 0（覆盖写入，`created=false`） |
| 识别并发或幂等键处理中 | 409 | 40900 |
| 分析规则异常 | 200 | 0（`analysisStatus=FAILED`，不回滚） |
| 预测接口 | 410 | 41000 |

> 错误码编号对照：`BAD_REQUEST = 40000`（参数校验失败，如 `items` 为空），`BIZ_REJECTED = 40001`（业务校验拒绝，如低置信未确认、`ruleVersion` 不存在）。二者 HTTP 状态均为 400，前端需按 `code` 区分而非状态码。


## 2026-11-23 社区私信 WebSocket

- 握手 `GET /api/v1/community/messages/socket`，使用 `Authorization: Bearer <accessToken>`；不在 URL 传令牌。身份绑定当前有效用户会话，禁用、过期、被替换的会话不得收发。生产小程序配置对应的 WSS socket 合法域名。
- 客户端文本帧 `{type:"PING"}` 或 `{type:"SEND",peerUserId:"对方ID",content:"正文",clientRequestId:"原发送编号"}`。ID 为正整数字符串，正文最多1000字符，请求编号规则与 HTTP 一致。发送继续复用行锁、唯一键与事务，重试沿用同一编号。
- 服务端帧统一 `{code,message,data,requestId}`；`data.type` 为 READY、PONG、SENT、DM_CHANGED 或 ERROR。SENT 携带 clientRequestId 和已入库的 message；错误也携带对应 clientRequestId，业务错误码沿用 HTTP。requestId 由服务端生成，不包含令牌或正文。会话失效先发401错误，再关闭4401。
- 仅事务提交后发布 DM_CHANGED，携带 peerUserId、kind（MESSAGE/READ）、messageId；只发送给本会话双方。Redis Pub/Sub 在实例间转发失效通知，不缓存正文；客户端按本人鉴权接口读取数据库真实消息。回滚不推送，离线不依赖推送缓存。
- 原消息 HTTP 接口保留。GET `/community/messages/{peerUserId}` 新增 `afterId`，与 beforeId 互斥；afterId 模式按ID升序读取之后的消息，hasMore 时继续用最后一条ID补拉（nextBeforeId 在此模式为null）。原beforeId向前分页语义不变。
- 小程序前台保持单条连接，25秒心跳，断线退避重连；退出/切换账号/退后台关闭连接并丢弃旧账号回调。连接成功、收到通知时补拉，连接不可用时回退HTTP；连接正常时30秒兜底核对，其他类型提醒仍沿用汇总轮询。消息不自动重发，未确认的发送可用同一编号重试。
- Nginx 透传 Upgrade/Connection 与 HTTP/1.1；本次不修改数据库结构。

## 2026-11-23 医生账号与提现审核入口整合

- 管理端“医生账号”上方增加“提现审核”按钮，表格新增“提现详情”列，按医生的小程序`doctorUserId`进入其全部状态的提现记录。提现页提供返回医生账号、查看全部提现入口，并维持路由和服务端原有管理员权限。
- `GET /admin/v1/doctor-withdrawals`增加可选正整数`userId`，复用既有按本人ID查询的分页及状态过滤；不传时保持全部医生查询，非法ID返回400。仅具`doctor:withdrawal:manage`的管理员仍能直接访问该页面，医生本人接口继续按绑定身份限制。
- 正常拥有医生账号权限时将提现审核侧栏入口整合到医生账号按钮；只有提现审核权限时保留侧栏入口。现有待审核提醒仍直达全局待审核列表，不保留此前医生筛选。
- 无数据库迁移，不执行审批或转账；新增筛选仅读取记录。

## 2026-11-23 订单完成后的余额记录

- 充值订单与问诊订单列表、详情的Order新增可空整数字段`balanceAfterCents`（分）：只在PAID且存在对应本人资金流水时返回该笔入账/扣款完成后的余额，合法0分保持为0；不使用当前钱包余额推算历史。
- 充值从`wallet_sandbox_ledger`按订单号和本人ID读取，问诊从`consultation_wallet_entry`按订单号和付款人ID读取，避免读取同一订单的医生收入余额。未完成订单或历史流水缺失返回null；小程序仅对已支付订单展示“充值后余额/支付后余额”，缺失显示“未记录”。
- 复用既有索引和流水快照，不新增数据库迁移，不修改充值、扣款、提现或已支付金额；保持现有身份隔离与分页。

## 2026-11-23 小程序本机账号切换与登录排版

- 登录页协议默认不勾选：未勾选点击三种登录入口、发送验证码或提交登录时，弹出协议提示，提供“同意”“拒绝”两个按钮。同意仅自动勾选协议，用户再次点击后继续；拒绝只关闭提示，保持未勾选。该勾选不代替登录后的服务端版本化免责声明确认。
- “切换已登录账号”仅在切换/添加账号流程进入登录页时展示；普通退出、会话过期和冷启动不展示。入口文字和箭头相邻居左，底部退出/切换按钮与上方卡片等宽，维持原高度。
- 小程序在“我的→退出登录”下方增加“切换账号”，切换流程中的登录页提供已保存账号入口。本机最多保留5个账号，按API环境隔离；只保存登录会话和基本展示信息，不保存验证码、密码或健康记录，令牌不绑定到页面data。
- 复用`GET /api/v1/users/me`及`GET /api/v1/consultation-doctors/me`校验候选会话和身份；校验请求使用候选令牌，不替换当前令牌、不触发当前账号的401退出处理。医生标签仅对应服务端APPROVED身份，标签本身不参与授权。
- 切换时先验证目标会话及其communityKey，校验成功且当前账号/环境/页面仍未变化才替换登录态；停止旧通知、清理账号缓存和临时拍照信息，保留其他已保存会话，再复用登录后的禁用状态与免责声明检查。失效会话要求重新登录，不根据账号ID或角色直接登录。
- 普通“退出登录”撤销当前会话并使其本机保存状态失效；切换或添加账号不撤销其他已保存账号的有效会话。同账号多终端登录限制沿用服务端规则。无新增接口、表结构或权限变更。
- 手机号和邮箱登录弹窗统一验证码按钮的高度、文字居中及禁用状态；不自动发送验证码。

## 2026-11-20 合并后的反馈迁移编号

- 保留远端已发布的V83（设备云凭证）、V84（设备类型型号）、V85（类型扩展）；本地反馈建表/设备关联迁移顺延为V86，反馈排序迁移顺延为V87，所有接口与类型编号保持不变。
- 已在本机执行旧反馈V83/V84的环境，应先停止旧后端、备份数据库，再仅将这两条已知脚本的Flyway历史对齐至V86/V87，并核对脚本、校验和、表结构与业务数据，最后执行远端设备V83～V85。不可直接重跑反馈建表或使用全局repair覆盖其他历史。
- 下文11月20日开发记录中的反馈V83/V84指合并前编号，发布使用V86/V87。
- 2026-11-23已在本机完成备份、空库及原数据副本验证后对齐：只调整两条已知反馈迁移历史，执行3份设备迁移，86份迁移校验通过；122张原业务表的既有字段和值保持一致。此记录仅说明该本机环境已对齐，其他环境仍需按自身历史执行检查。

## 2026-11-20 反馈分类排序与表驱动维护

- V84仅将`feedback_type.id=5`的`sort_no`调整为35，不修改已执行的V83。统一顺序为产品建议、Bug问题、功能诉求、设备支持、其他，类型编号保持不变。
- 管理端“刷新”、小程序反馈页下拉刷新同时重读类型字典；后端不缓存字典。以后通过表新增/改名/排序/停用普通反馈分类，刷新即可生效，无需修改枚举、前端选项或重新部署。旧类型停用后仍在历史反馈中回显，已引用类型不物理删除、不重用编号。
- 类型表字段：`id`为1～255未占用编号，`name`为类型名称，`sort_no`越小越靠前，`enabled=1`可提交，`device_related=1`启用现有设备选择/型号说明校验。新增分类沿用已有提交、筛选、回复流程；新增支付、附件等业务能力仍需开发对应逻辑。

例如新增分类（先确认编号6未使用），修改后刷新页面：

```sql
INSERT INTO feedback_type (id, name, device_related, enabled, sort_no)
VALUES (6, '账号问题', 0, 1, 25);
-- 改名与排序
UPDATE feedback_type SET name = '账号相关', sort_no = 25 WHERE id = 6;
-- 停用，保留已有反馈
UPDATE feedback_type SET enabled = 0 WHERE id = 6;
```

## 2026-11-20 反馈类型表与设备支持反馈

- 负责人：Codex（用户要求），覆盖小程序反馈页和管理端反馈管理；V83新增`feedback_type`类型表，编号1产品建议、2Bug问题、3功能诉求、4其他、5设备支持。`feedback.feedback_type`外键关联类型；历史编号与记录保留，启用状态控制可提交类型。
- 新增`GET /api/v1/feedbacks/types`（登录用户）及`GET /admin/v1/feedbacks/types`（反馈管理权限），返回`[{id,name,deviceRelated}]`，按类型表排序；均沿用ApiResponse。
- `POST /api/v1/feedbacks`保留`feedbackType,contentText`，增加可选`deviceId`（字符串ID）、`deviceDescription`（最多120字符）。设备相关类型必须提供本人已绑定设备ID或非空品牌型号说明；校验设备归属，不能关联他人/已解绑设备；非设备类型不得携带设备字段。设备行加锁校验归属，防止同时解绑导致误关联。
- `feedback.device_id`可空外键关联`user_device.id`，物理删除设备时SET NULL；`device_description`保存提交时的型号/名称快照，历史反馈不依赖设备后续绑定人。不要求不支持的设备先绑定。
- 用户/管理端列表新增`feedbackTypeName,deviceId,deviceDescription`；管理端类型筛选沿用数值ID，并展示设备说明。仅新增反馈入口、筛选和展示，原官方回复与提醒流程不变。
- 验收：类型数据库驱动、旧反馈兼容、设备支持提交/查询/回复、设备越权及解绑并发校验、小屏布局；后端重建重启执行V83，小程序重新编译，管理端刷新。

## 2026-11-20 编辑资料运动习惯与其他胰岛素

- 小程序将运动习惯改为带填写提示的多行输入，空白保持未填写，沿用 `health.exerciseHabit` → `form.exercise` → `PUT /api/v1/users/me/health-profile.exerciseHabit` 的映射，最多256字符。
- 胰岛素分组增加“其他胰岛素”及名称输入，沿用 `medication` 文本字段，其他名称以“其他胰岛素：名称”记录；多个名称分别加前缀后用分号分隔，读取时还原对应输入。已选择但未填名称时提示填写或取消；已有具体药物和历史自由文本不丢失，不自动推断旧记录的药物类别。无后端字段或数据库变更。

## 2026-11-20 文章管理整合举报入口

- 管理端文章页在“标签管理”右侧提供“举报管理”，复用 `/content/community-reports`，不再显示独立侧栏菜单；子页使用文章管理高亮及“首页/文章管理/举报管理”面包屑，并提供返回文章入口。
- 按钮红点复用 `GET /admin/v1/work-reminders` 中 REPORT 的 pendingCount，表示尚有待处理举报。复用现有5秒前台轮询，不额外请求举报列表或增加轮询；全局标记已读不消除未处理提示，处理成功后刷新汇总。缓存只在内存，按管理员和登录令牌隔离，退出/换号清理；后端接口、权限和数据结构不变。

## 2026-11-20 文章详情浏览量回传社区列表

- 沿用 `POST /api/v1/community/articles/{id}/views` 返回的 `viewCount`，不修改作者排除和同账号同文章每日去重规则。详情页仅在收到成功响应后，通过小程序页面 EventChannel 回传文章ID及真实浏览量。
- 社区页仅更新相同登录会话下对应文章的浏览数字，保留推荐种子、列表顺序、分页及滚动位置，不额外请求推荐列表或重复记录曝光。换账号、已卸载页面、不匹配文章及非法计数不回填，迟到的较小计数不覆盖新值。

## 2026-11-19 支付返回及提现默认收款账号

- 小程序收银台前台每2秒串行查询本人充值订单，后端同一待付订单查单限频调整为至少1秒；只在服务端确认PAID后卸载网页并直接返回原付款页，不以网页加载、回跳或前端消息作为到账依据。隐藏、卸载、切换账号及订单终态停止查询。
- 新增`GET /api/v1/wallet/withdrawals/recipient`，本人鉴权、no-store，仅审核通过医生可用。返回`payeeUserId/source`，优先取本人当前沙箱应用及商家下上次使用的提现收款账号（HISTORY），否则查询本人最近一笔已入账充值（RECHARGE），经SDK验签并核对订单号、交易号、金额、商家、应用及成功状态后读取买家UID；无匹配账号返回空（NONE），不创建订单、不入账、不转账。
- 小程序自动带入收款账号，页面仅展示掩码及来源，可切换到手动填写；识别失败不阻塞提现记录加载。提现申请仍携带经本人确认的UID，后端原有金额、身份、审核和5工作日规则不变。不得使用全局共享买家账号作为所有用户的默认收款账号。
- “我的问诊”使用现有状态区分等待接诊、接诊中、已出具问诊单及结束；只强化状态展示和详情/交流入口，不在列表泄漏付费问诊单正文。

## 2026-11-19 管理端待办提醒补全

- 复用`GET /admin/v1/work-reminders`和`PUT /admin/v1/work-reminders/read`，新增DOCTOR_REVIEW（doctor:review:manage，待审核医生）、WITHDRAWAL_REVIEW（doctor:withdrawal:manage，待审核提现）、ARTICLE_REVIEW（content:news:list，待管理员终审文章）、GLUCOSE_PENDING（health:alert:view，尚待处理的异常实测记录）。原举报、反馈、食品审核和血糖更新提醒保留。
- 每类仅返回该权限可见的真实待办数量、未读数量、最新时间及集合快照，不返回医疗正文或收款信息。医生重新提交、文章重新进入终审、血糖测量更新时，旧已读回执不吞掉新版本；提现使用冻结事件ID关联唯一申请。一次已读最多提交8类快照，按当前管理员独立保存，已读不改变审核/处理状态。
- 管理端前台沿用5秒轮询和顶部信封红点；打开消息跳转对应待审核/待处理列表并重置旧筛选、页码，成功处理后立即刷新汇总。浏览器隐藏暂停轮询，恢复后立即检查；没有相应权限不展示该类提醒。

## 2026-11-19 数据看板真实汇总

- `GET /admin/v1/dashboard`，要求`dashboard:view`，返回统一ApiResponse及no-store。全部指标在只读事务内查询业务库，无模拟数据回退；时间口径为Asia/Shanghai。
- 返回users(total/today/active)、records(todayGlucose/todayMeal/monthTotal)、content(newsViews/newsCount/feedbackPending)、trend、complianceDist、channelDist、nodeHeat、foodCount，以及generatedAt/rangeStart/rangeEnd。近14天包含今天，按日期升序补足14点，缺数据为0；血糖/饮食按record_date统计，新增用户按注册时间统计。monthTotal为本月实测血糖条数，active为近14天登录的正常用户。
- 用户总数与记录统计排除逻辑删除和已注销账号，记录排除逻辑删除；血糖只统计glucose_record实测值。资讯统计已发布且发布时间不晚于查询时刻的文章，浏览数沿用community_article_view记录口径；反馈按尚无有效回复统计；食品数量统计未删除食品。
- 用户达标率分布仅包含近14天有实测值的用户，范围沿用用户管理的`3.9≤值<7.8`，按四舍五入后的达标率分为≥70%、40%～<70%、<40%。九时段记录量合并实测和饮食条数，不将饮食预测值计为实测。
- 管理端生产模式必须调用真实看板接口，失败显示错误并允许重试。明确开启演示模式时才显示模拟统计，演示趋势日期也按当前近14天生成。

## 2026-11-18 问诊消息按会话提醒

- 信息汇总增加consultationConversations（最多20个有未读消息的问诊，按最新未读消息倒序），每项为consultationId/title/peerName/lastMessageId/unreadCount；同一问诊仅一项，连续消息累计未读数。未读总数consultations不受20项限制。只返回本人患者/有效接诊医生有权访问的会话，不返回消息正文。
- 小程序主导航页面显示可点击的问诊新消息提醒，问诊页提供固定消息入口；记录页“提醒与回复”按具体会话合并展示并可直达聊天。连续未读消息只更新已有提醒；打开同一会话不另弹提示，查看其他会话不屏蔽新消息。只在具体聊天展示或用户主动标已读时更新已读游标。
- 用户确认不同问诊仍分开，不跨问诊单合并聊天或已读。提醒显示具体问诊标题，避免同一医生/患者的不同求助看起来像重复会话。

## 2026-11-18 独立问诊聊天与未读提醒

- 小程序问诊详情通过“进入交流”打开独立聊天页，沿用GET/POST `/api/v1/consultations/{id}/messages`的2000字、游标分页和幂等发送；聊天不出具或解锁付费问诊单。GET消息不自动已读。
- `GET /api/v1/consultation-conversations?pageNum=1&pageSize=20`：仅当前患者本人或审核有效的接诊医生可见，返回PageResult，条目包含consultationId/title/peerName/peerRole/lastContent/lastMessageId/lastMessageAt/unreadCount。仅返回有交流记录的已接诊问诊，列表查看不清除未读。
- `PUT /api/v1/consultations/{id}/messages/read {throughId}`：加载并展示聊天后，按本次已展示的对方消息ID标为已读。校验当前身份、问诊归属和该消息确属对方；已读游标只增不减，后到的新消息继续未读，重复操作幂等。C端接口均no-store。
- 原`GET /api/v1/community/information/summary`增加consultations和latestConsultationMessageId，总数包含问诊未读；现有5秒全局轮询复用。记录页“提醒与回复”显示“问诊交流”，点击进入会话列表，再打开具体会话后才已读。`PUT /user-reminders/information/CONSULTATION/read`及顶部read-all支持问诊消息，以本次每个会话的最大未读消息ID为界。
- V79仅新增consultation_message_read保存每个用户每个问诊的已读游标，不修改历史消息、问诊报告或资金。未接诊和第三方禁止读取聊天；关闭问诊保留历史但不能发送。

## 2026-11-17 管理端文章、评论与标签入口整合

- 管理端文章页顶部提供全部评论/标签管理，文章行右侧“查看评论”跳转评论页并携带newsId。评论与标签独立路由保留且沿用原权限，侧栏统一从文章管理进入，子页提供返回入口。
- `GET /admin/v1/community/comments`新增可选正整数`newsId`，列表和total在分页前按该文章过滤；未传保持全站评论查询，其他审核/隐藏/关键词条件可组合。保留`content:news:list`读权限和原写权限，不新增表或修改评论内容。

## 2026-11-16 求助广场隐藏本人求助

- `GET /api/v1/consultations`新增可选布尔参数`hideMine`，默认false；仅普通广场（mine=false且assigned=false）生效，按当前登录用户排除patient_id，不接受客户端指定排除用户。过滤在数据库分页前执行，列表和total使用同一条件。我的问诊及医生已接诊列表保持原有范围。
- 小程序广场顶部提供“隐藏我的求助”切换，记住本机偏好；切换分类、加载更多及下拉刷新保留选择，切换开关重置分页，迟到响应不覆盖当前筛选。

## 2026-11-16 问诊配图、医患交流与沙箱提现

- 发布问诊新增可选imageMediaIds（最多6张、每张5MB、bizType=9，必须本人上传的有效图片）。图片与求助在同一事务关联；广场不返回图片。GET /consultations/{id}/images及/images/{mediaId}仅患者本人和有效接诊医生可读，响应no-store；后台医生使用/admin/v1/doctor/consultations/{id}对应子路径。
- GET/POST /consultations/{id}/messages提供问诊内独立交流，发送content/clientRequestId，按发送者和请求编号幂等，最多2000字；只允许本人患者和接诊且资质有效的医生，WAITING不开放交流，CLOSED不能发送。支持afterId增量和beforeId历史翻页（每次最多50条），不因发送交流消息出具或解锁付费问诊单。后台医生有相同路径，受doctor:consultation:manage控制。
- 继续沿用充值订单→支付宝沙箱支付→验签通知/主动查单→钱包余额→100分问诊订单。金额、收款医生和成功状态均由服务端确定。回调POST /api/v1/payments/alipay/sandbox/notify校验签名、AppID、商家、订单、金额、交易号和交易状态，订单/余额/唯一流水同事务落库，重复回调只确认原结果。真实公网回调地址须由部署环境ALIPAY_SANDBOX_NOTIFY_URL配置，未配置时使用主动查单，不宣称公网已联通。
- 医生沙箱提现：GET /wallet/withdrawals/summary、GET/POST /wallet/withdrawals；提交amountCents/clientRequestId，金额以分保存，先建提现订单并冻结可提现问诊收入。余额中的income_available_cents独立跟踪问诊收入：问诊入账增加、消费按剩余余额收缩、冻结减少、拒绝恢复；充值不增加该额度。历史额度按现有问诊收支净额保守回填，避免消费完收入后重新充值套出提现额度。
- 管理员在/admin/v1/doctor-withdrawals查询并审批（version+审核意见，独立doctor:withdrawal:manage权限）；拒绝解冻，通过后计算第5个工作日的预计发放日期，定时任务到期模拟发放并记录唯一流水。状态PENDING/APPROVED/REJECTED/COMPLETED，所有页面明确仅沙箱模拟，不向支付宝真实转账。申请人处于注销中/已注销（accountStatus=3/4）时，PENDING 单仅可 REJECTED（解冻退款），APPROVED 返回 409「用户注销中，仅可驳回」；列表响应新增申请人 `accountStatus` 供管理端标识。
- 工作日以已配置wallet_work_calendar例外日期为准，未配置按周一至周五；管理员可在提现管理配置节假日及调休，已批准订单的预计日期保留快照。V70新增问诊配图、交流、提现订单、提现流水及工作日历，沙箱余额增加冻结金额。

## 2026-11-16 当天标签兴趣与推荐换批

- 推荐兴趣仅使用北京时间当天0点至查询时间的有效阅读、点赞、收藏，权重1/3/5，按启用标签汇总并L2归一化。昨天及更早行为不参与兴趣；点赞、收藏分别保存发生时间，修改收藏不会将旧点赞误算为今日点赞。
- 基础分仍为60×兴趣+15×热度+15×新鲜度+10×关注。最终分=基础分×重复系数×0.95+探索分（0～5）。已点赞/收藏文章48小时内系数0.12，之后5天线性恢复至1；近24小时阅读、近6小时推荐下发也逐步恢复，取最小系数。按标签推荐其他内容，不直接提升本人已点赞文章；不改变点赞/收藏列表。
- `GET /community/articles`新增可选`refreshSeed`（8～64位字母数字_-）、`excludeIds`（本批已加载ID，逗号分隔，最多200个）。仅推荐、非关注且无搜索时生效；加载更多保留种子并排除本批已有文章，取剩余候选前N篇。一轮最多200篇，重新进入或下拉刷新开启新一轮。旧客户端可继续原分页。
- `POST /community/recommendation/exposures {newsIds:[...]}`记录成功渲染的列表（1～50个正ID），仅保存当前登录用户有权看到的已发布文章，独立于阅读统计；迟到响应不提交曝光。种子仅影响小幅探索分，不接受客户端兴趣向量、用户身份或分数。账号注销同步清除本人的推荐下发记录。
- 推荐管理同步展示今日兴趣、基础分、重复系数、探索分和最终分，管理端预览不记录曝光。V69新增独立互动时间、本人推荐曝光和索引；旧互动时间按现有修改时间一次性回填，之后独立维护。

## 2026-11-16 医生后台、角色菜单与账号绑定

- 管理端新增与系统管理同级的“医生管理”：管理员可见医生审核、医生账号；医生仅可见获授权的接诊工作台、我的问诊、我的收入。旧 `/user-service/consultations` 跳转至 `/doctor-management/reviews`，页面使用统一 page-wrap/kt-card/分页布局。
- 沿用若依 sys_user/sys_role/sys_menu/sys_role_menu 与 JWT/Redis 登录；医生角色编码 doctor，前端 role=doctor。V68 初始化医生目录、独立权限和默认角色菜单，增加医生小程序用户与后台运营身份的一对一绑定表，不创建默认医生或密码。
- 管理员 `GET /admin/v1/doctor-accounts` 分页读取医生及绑定账号；`POST /doctor-accounts/{userId} {username,password}` 为审核通过的医生创建后台账号；`PUT /doctor-accounts/{userId} {status,password?}` 启停或重置密码。分别需管理员及 doctor:account:manage。医生审核改为 doctor:review:manage。
- 管理员 `GET/PUT /admin/v1/doctor-role-permissions` 查询或保存 doctor 角色的功能授权（permissions 数组），仅允许 doctor:workbench:view、doctor:consultation:manage、doctor:income:view。系统角色管理/菜单管理仍可维护同一组真实若依数据；更改后医生重新登录加载最新菜单。
- 医生接口 `/admin/v1/doctor/workbench`、`/doctor/consultations`、`/doctor/consultations/{id}`、`/{id}/claim`、`/{id}/report`、`/doctor/income`。当前登录后台身份从绑定解析小程序医生ID，且须持有效 doctor 角色、相应功能权限、有效绑定及已通过资质；不能传用户ID访问他人健康资料或收入。
- 医生后台会话不能访问原管理员业务接口；菜单隐藏不替代后端权限。即使误授其他角色或权限，仍限制为医生接口及本人会话信息/退出入口。未获功能授权时显示“暂无可用功能”，避免跳转循环。

## 2026-11-16 问诊与沙箱钱包支付

- 本轮开放求助发布、医生申请/审核、接诊、出具咨询建议及患者付费查看。所有C端接口使用当前登录身份，响应no-store。公开广场仅提供标题、分类、状态及匿名展示名，详细健康描述仅患者本人和该单接诊医生可读。
- `GET /consultations/capabilities` 返回ACTIVE能力，paymentProvider为WALLET_SANDBOX，费用100分。`POST /consultations`沿用原PublishRequest，按用户+clientRequestId幂等，成功保存。`GET /consultations`支持mine、assigned、topic及分页；`GET /consultations/{id}`返回本人/接诊权限和问诊单访问状态。
- `GET/PUT /consultation-doctors/me`查询/提交医生申请，字段realName、hospital、specialty、licenseNumber、qualificationNote。申请为PENDING，仅管理员可审核为APPROVED/REJECTED/DISABLED，审核写入操作人、意见及版本。医生身份不由前端提交字段决定。
- `POST /consultations/{id}/claim`仅已审核、已开通钱包医生可接诊，禁止本人接本人求助；状态WAITING→IN_PROGRESS。`POST /consultations/{id}/report`由接诊医生提交assessment、medicationAdvice、followUpAdvice及clientRequestId，出单后REPORT_READY，重复提交须内容一致，问诊单正文不可覆盖已出具版本。
- `GET /consultation-reports/{id}`返回问诊单元信息，正文仅出单医生或已支付的所属患者可读。其他用户404。`POST /consultation-orders`沿用reportId/clientRequestId创建本人的100分订单，报告、患者和医生均从服务端读取。
- `POST /consultation-orders/{orderNo}/payments`要求provider=WALLET_SANDBOX。先锁订单，再固定顺序锁双方有效且已开通钱包的账号与余额，同一事务扣患者100分、加医生100分、两条唯一流水、标记PAID/SETTLED/unlocked_at；不足返回400并保留待支付订单，重复支付返回原结果。沙箱余额沿用已验签充值，不能通过问诊接口自行增加。
- 管理端`GET /admin/v1/consultation-doctors`分页查询，`POST /admin/v1/consultation-doctors/{userId}/review {status,reviewNote,version}`审核。要求user:manage权限和管理员身份，版本冲突返回409。管理端“用户与服务→问诊管理”展示申请资质和审核结果。
- V67新增医生档案、求助、问诊单和问诊钱包流水；复用V64问诊订单及V66沙箱余额。该轮是沙箱咨询功能，医生填写的建议供问诊沟通，平台不自动生成处方。

## 2026-11-13 沙箱付款码过期展示

- 付款页将 pngBase64 转为内存中的 PNG data URI，直接交给 image 组件展示。二维码展示和清除跟随页面生命周期。
- 小程序根据付款接口的 expiresAt 展示有效期，到期清除二维码并显示过期状态；付款接口现有40900“支付码已过期”响应也进入相同状态。
- 过期后保留主动查单，已确认付款仍展示到账结果；“重新充值”返回钱包由用户再次确认创建订单。图片加载失败显示明确重试入口。

## 2026-11-12 支付宝沙箱充值闭环

- 本阶段仅钱包充值；医生、报告与问诊单尚未实现，问诊支付继续501，禁止对不存在的问诊单收费或伪造医生结算。
- 仅固定支付宝沙箱网关，禁止生产网关。配置 `ALIPAY_SANDBOX_ENABLED/APP_ID/PRIVATE_KEY/PUBLIC_KEY/SELLER_ID` 后才启用；`ALIPAY_SANDBOX_NOTIFY_URL` 可选，公网回调推荐配置。本地无公网回调时可主动查单确认。不在日志、接口或小程序存放私钥。
- 微信原生支付接口不用于支付宝；采用 `alipay.trade.precreate` 生成沙箱二维码，沙箱买家扫码。`POST /api/v1/wallet/recharge-orders {amountCents,clientRequestId}` 创建当前用户订单，1～1000元，幂等编号不可换金额；未开通钱包或配置不足不创建订单。
- `POST /wallet/recharge-orders/{orderNo}/payments` 返回 `{orderNo,status,amountCents,qrCode,pngBase64,expiresAt}`；二维码最多15分钟，失败保留待支付订单可重试。`POST /wallet/recharge-orders/{orderNo}/refresh` 通过支付宝SDK主动查单，每订单最多5秒一次，返回本人订单；不采信客户端支付结果。上述入口均C端鉴权、no-store。
- `POST /api/v1/payments/alipay/sandbox/notify` 唯一匿名回调入口，只接受表单，拒绝重复参数，RSA2验签并校验AppID、商家UID、订单号、金额、支付渠道和状态。该协议要求成功回调返回纯文本success，失败返回failure（ApiResponse的第三方协议例外）。
- V66增加 `wallet_sandbox_account` 与 `wallet_sandbox_ledger`，只保存沙箱测试余额，和未来真实资金隔离；充值订单增加应用/商家快照、二维码和过期时间、查单节流时间。只有验签通知或SDK验签查单达到TRADE_SUCCESS/TRADE_FINISHED才在一个事务中标记已付、增加沙箱余额和写唯一流水；重复回调不重复到账。TRADE_CLOSED关闭未付款订单；付款不因本地二维码过期被丢弃。
- 钱包摘要保留开通字段，增加 `sandbox:true`，已开通时返回沙箱余额和ledgerReady=true；rechargeEnabled/paymentEnabled依赖完整有效配置。页面明确标记沙箱余额、测试资金，不能提现、消费真实资金或给医生分账。真实钱包仍待后续资金业务接入。

## 2026-11-12 按需开通钱包与社区分类入口

- 所有有效C端账号都有钱包入口，无需创建资金账户即可查看；首次使用由本人确认开通。V65在 `user_account` 增加可空 `wallet_activated_at`，未开通为null；不新增资金账本，不自动充值。
- `GET /api/v1/wallet` 在原摘要上增加 `available:true,activated,activatedAt`；余额仍为null，支付和充值能力仍为false。
- `POST /api/v1/wallet/activation` 无需请求体，仅使用当前登录账号；条件更新首次开通时间，重复调用返回相同开通状态和时间（幂等）。不可代其他用户开通。开通不会创建订单、充值、扣款或授予问诊单权限。
- 社区快捷入口按类别聚合：评论（收到的评论/我的评论）、关注（我的关注/新关注我的）、点赞（我的点赞/收到的点赞）、收藏（我的收藏/收到的收藏）、信息（仅私信），保留找糖友；热榜保留在下方信息流标签。
- 已有关注/点赞/收藏/评论/通知接口保持不变。打开分类不标已读，打开具体互动页面后仅标该条互动已读；私信依旧由会话页面处理消息已读。各快捷入口红点仅统计自身类别，记录页全局提醒仍汇总全部类别。

## 2026-11-12 钱包管理与我的订单（页面、订单表和只读接口）

- “我的”新增钱包管理、我的订单；订单按充值/问诊、状态分页，只展示当前登录用户的数据。接口全部要求C端身份且响应 `Cache-Control: no-store`。
- `GET /api/v1/wallet` 返回 `{balanceCents:null,currency:"CNY",ledgerReady:false,rechargeEnabled:false,paymentEnabled:false,consultationFeeCents:100}`。目前尚无钱包余额账本，不通过订单金额推算可用余额；页面显示待开通。
- `GET /api/v1/wallet/recharge-orders`、`GET /api/v1/consultation-orders` 支持 `pageNum/pageSize/status`，状态可选 `PENDING/PAID/CLOSED/REFUNDING/REFUNDED`，未传查询全部；分页上限50。详情为上述路径追加 `/{orderNo}`，不存在或属于其他用户统一404。
- 订单只读字段：`orderNo,type,title,status,amountCents,currency,createdAt,paidAt,closedAt,creditedAt,consultationId,reportId,doctorUserId,settlementStatus`。金额为整数分；问诊固定100分。只读订单不是报告授权依据，当前问诊报告接口仍关闭。
- `POST /api/v1/wallet/recharge-orders {amountCents,clientRequestId}` 预留100～100000分（1～1000元），请求编号8～64位；校验后HTTP501/code50100，不插入订单、不改变余额。问诊创建订单和支付接口继续501；前端不得声称已支付、已到账或已给医生转账。
- V64新增且仅新增 `wallet_recharge_order`（充值订单）与 `consultation_order`（问诊单查看订单）。订单号唯一、同用户请求编号唯一、渠道流水唯一；问诊保存患者/问诊单/医生引用、100分及结算状态。同一用户的同一报告只允许一个待支付/已支付/退款中订单。未来患者/医生表关联和余额账本随真实业务另行接入。
- 未来支付必须验签、核对服务端金额与订单归属、回调幂等；充值到账、钱包扣款、问诊授权与医生结算各有明确时间字段。本期不提供支付回调和资金写接口。

## 2026-11-12 问诊页面与接口预留（尚未开放业务）

- 小程序第二个Tab由设备管理改为问诊；设备管理改为“我的”下普通页面，绑定/同步/解绑接口保持不变。
- 本期为界面与接口预留，不创建真实求助、医生问诊单、订单、支付或分账记录。所有接口要求C端登录；无模拟患者、医生、付款成功或处方数据。
- `GET /api/v1/consultations/capabilities` 返回 `{mode:"PREVIEW",submissionEnabled:false,doctorServiceEnabled:false,paymentEnabled:false,feeCents:100,currency:"CNY",paymentProvider:"ALIPAY_SANDBOX"}`。
- `GET /api/v1/consultations?mine=false&topic=&pageNum=1&pageSize=10` 返回空PageResult；`GET /api/v1/consultations/{id}`、`GET /api/v1/consultation-reports/{id}` 返回404。公开广场未来仅返回脱敏摘要，完整健康资料仅对本人及获准接诊的医生开放。
- `POST /api/v1/consultations` 预留 `{title,topic,symptoms,glucoseNote,medicationNote,anonymous,clientRequestId}`；本期校验后返回HTTP501 / code50100，内容不落库。客户端提供本地页面预览，并明确标注尚未发布。
- `GET /api/v1/consultation-orders` 返回空PageResult，`GET /api/v1/consultation-orders/{orderNo}` 返回404。
- `POST /api/v1/consultation-orders {reportId,clientRequestId}` 及 `POST /api/v1/consultation-orders/{orderNo}/payments {provider:"ALIPAY_SANDBOX",clientRequestId}` 返回HTTP501 / code50100。本期支付按钮不可扣款；1元仅为展示的问诊单查看费用，收款对象展示为出具问诊单的医生，实际账户/结算尚未接入。
- 后续接入须由服务端确定金额100分、报告所属患者与出单医生；验签并确认支付到账后才授予报告阅读权限。未付款响应不得包含被锁定的报告正文、用药细节；禁止客户端付款成功回调直接解锁。订单需幂等、支付回调去重，医生收款以服务端结算记录为准，不根据前端传入的金额/医生账户转账。
- 医生身份/资质审核、接诊、出单、处方审核与药品购买，以及支付宝沙箱SDK/回调/退款/结算均留待后续，本期不提供可执行处方，不自动开药。无需新增数据库迁移。

## 2026-11-09 测量更新提示与管理员消息已读

- 用户提醒 `REPLY` 增加 `recordUpdated/currentGlucoseValue/currentRecordedAt`。建议继续对应原测量快照；原记录更新后明确展示新旧值，原先已读的旧建议重新提醒一次。已读 revision 包含当前测量，迟到的旧 revision 返回409，不能清除新的提示。
- `GET /admin/v1/work-reminders` 按当前登录管理员返回未读总数；各类别增加 `pendingCount/revision/recordId`。已读待办仍保留，未读数为0时不显示红点。新增 `GLUCOSE_UPDATE`（`health:alert:view`）：最近处理的测量快照与当前血糖不一致，包括当前已恢复正常的记录。
- `PUT /admin/v1/work-reminders/read`，请求 `{revisions:{REPORT:"…",FEEDBACK:"…",FOOD_REVIEW:"…",GLUCOSE_UPDATE:"…"}}`；可传一个类别或页面展示的全部类别。revision 是已展示来源快照集合的SHA-256，仅保存该管理员的已读回执，不更改待办状态；集合已变化返回409，未授权类别返回403，整体事务回滚。
- 管理员异常详情允许查看已有处理历史、当前已正常的记录；当前正常时只读。管理端信封可携带 `recordId` 定位对应详情。原异常处理接口继续检查血糖快照和事件版本。
- 新增V63已读回执迁移。所有新增查询/写入使用MyBatis XML，响应保持ApiResponse。
## 2026-11-09 健康档案血糖控制目标人群字段（glucoseGoalProfile）

`user_health` 新增 `glucose_goal_profile`（TINYINT UNSIGNED，0=一般/1=较严格/2=较宽松/3=妊娠期，默认 0），独立于 `diabetes_type`，作为预测模块的目标分层兜底来源；本批仅落字段与档案读写链路，不改变预测算法行为。V56 迁移新增该列并默认 0，存量数据回落为「一般」。

- 读：`GET /users/me` 的 `health.glucoseGoalProfile` 全量返回该字段（0~3 数字）。
- 写：健康档案保存接口 `PUT /users/me/health-profile` 请求体新增可选 `glucoseGoalProfile`，取值 0~3；**缺省（字段不存在或为 null）= 不修改**（R7 例外，区别于全量保存「null=清空」），不清空、不回写 0。旧版本客户端不携带该字段时保留历史选择，不被静默重置。
- 校验：取值须为 0~3 的整数，越界返回参数校验错误 400。
- 前端建档页新增「血糖控制目标」picker，选项文案：一般（默认）/较严格（年轻、无并发症）/较宽松（65 岁以上或容易低血糖）/妊娠期（含妊娠糖尿病）；选择「妊娠期」时附提示「如不确定请咨询产科医生」。旧版本客户端不展示该字段。

## 2026-11-09 餐后预测响应增补分层目标与状态字段（P2）

`POST /api/v1/predictions/meal-glucose` 响应**增补**（只增不改，前端暂不消费）：

- `recommendationStatus:string`：IN_RANGE|ABOVE|BELOW|LOW|DANGER|INFEASIBLE（INFEASIBLE 由后续离散搜索阶段产生，本批不返回）。
- `targetLower:number` / `targetUpper:number`：生效目标区间（餐后 2h），由分层目标解析得到。
- `targetSource:string`：PROFILE|GENERAL|GLOBAL。
- `effectiveProfile:string`：GENERAL|YOUNG_NO_COMPLICATION|OLDER_HYPOGLYCEMIA|GDM（diabetesType=3 强制取严为 GDM）。
- `caution:boolean`：cur≥10 且非 DANGER 时为 true。
- `statusHints:string[]`：状态提示词 key 数组（前端映射 i18n 渲染，key 与文案见方案 §4.3）。

分层目标来源：`glucoseGoalProfile`（0一般/1较严格/2较宽松/3妊娠期）+ diabetesType 取严（R6）→ 四档 targetUpper 10.0/7.8/10.5/6.7。目标分层仅用于状态判定与推荐约束，**不进收缩模型**（收缩锚点仍固定 7.8）。

本批为双路并行：既有 `predictNow/predictSuggest/suggestCarbs/suggestText` 语义、目标反解路径与 `dangerHigh=10` 均保持不变；新增字段只增不改，前端与统计在下阶段接入。

## 2026-11-10 餐后预测建议语义切换（P3）

`POST /api/v1/predictions/meal-glucose` 建议语义自 v2.1 起变更（`algorithmVersion` 升级为 `v2.1`）：

- 收缩锚点恒为 7.8（`defaultTarget`），与用户 `targetPostprandial/targetFasting` 及分层目标解耦；删除目标反解路径（消除 `predictSuggest ≡ target` 恒等式）。
- 建议份量由离散搜索 + `planCarbs` 复算得到（候选档 100%/90%/…/50%，ABOVE 向下、BELOW 向上 110%~150%）。
- `dangerHigh` 由 10 调整为 **13.9**（`cur≥13.9 → DANGER`）；`cur∈[10,13.9)` 且非 DANGER 叠加 `caution=true`。
- `predictSuggest` 语义：`IN_RANGE/LOW` = `predictNow`；`ABOVE/BELOW` = 复算后预测值；`DANGER/INFEASIBLE` = `null`。
- `suggestCarbs`：`IN_RANGE/LOW` = 当前碳水；`ABOVE/BELOW` = 复算 `planCarbs`；`DANGER` = 0；`INFEASIBLE` = null。
- `statusHints` 新增 `infeasible_normal` / `gdm_infeasible`（搜索无解时按人群区分）。

新增算法参数（`PredictionProperties`）：`minPortionRatio=0.5`、`safetyMargin=1.0`、`safetyMarginGdm=0.3`、`minMealCarbs=30`；GDM/老年不允许 0 碳水（`planCarbs` 下限 30g）。

## 2026-11-09 社区热度排行榜（热榜专用公式 + Redis ZSET）

`GET /api/v1/community/hot-articles`：需 C 端登录。可选 `limit`（默认 10，最大 10）。返回 `{ records, generatedAt, total }`：`records` 元素与社区 feed 的 `Article` 相同；`total` 为本次实际返回条数（经当前用户可见性与「减少此类内容」过滤后可能不足 10）；`generatedAt` 为榜单快照生成时间（ISO-8601）。

**热榜专用打分（方案 C，不同于推荐 V1 的 popularity）**：

```
raw = 3*like_count + 5*collect_count + 4*有效评论数 + 1*去重浏览数
score = LN(1+raw) / POWER(发布至今天数小时差 + 12, 1.5)
```

有效评论：`community_comment` 中顶级评论（`reply_to_comment_id IS NULL`）且 `is_deleted=0`、`is_hidden=0`；去重浏览：`community_article_view` 行数。候选为已发布、到达发布时间、作者有效的文章。时间衰减避免旧帖永久霸榜；与推荐里的 `min(1,ln(1+H)/ln(101))` 口径分离，推荐 `sort=RECOMMEND` 行为不变。

实现：MySQL 全量重算为权威，结果写入 Redis ZSET（member=`newsId`，score=热榜分）；读路径 `ZREVRANGE WITHSCORES` 多取 id，再 **一次** `published+readable + id IN` 批量灌装（与 feed 列表同口径，无逐条 `get`）。缓存健壮约定：

- **穿透**：空榜写入占位 member `__empty__`；读侧区分 HIT / EMPTY / MISS，EMPTY 视为缓存命中，**不再打 MySQL**。
- **击穿**：物理 TTL（默认 30min）+ 逻辑新鲜度（默认 2min，meta `generatedAt|logicalExpireAt`）。逻辑过期仍返回旧榜，**异步**抢锁重建；MISS 同样异步重建，请求线程**不 sleep**，直接吃进程快照或空，**禁止无锁全员 SQL / 禁止请求线程同步全量重算**。
- **雪崩 / Redis 宕机**：同 JVM 内 MySQL **单飞** + 进程短快照。接口仍 200。
- **锁**：SETNX value 为 UUID；释放用 Lua 比对 value 再删，避免误删他人锁。

定时重建 + 双 key `RENAME` 切换。不在点赞/浏览主链路强绑增量更新。无新表。

## 2026-11-05 用户提醒查看与已读

- `PUT /api/v1/user-reminders/read-all?date=YYYY-MM-DD`：弹窗顶部“全部已读”。在同一可重复读事务中，将指定日期异常实测、全部未读公开回复及六类信息统一标记已读；回复分批处理，不限于弹窗当前展示的3条。使用本次事务快照，不删除原记录，事务失败整体回滚，后到的新内容继续保持未读。

- `GET /api/v1/user-reminders?date=YYYY-MM-DD&pageNum=1&pageSize=3`：当前用户的未读提醒；返回 `{date,alerts,replies}`，alerts为指定日期的异常实测，replies为未读管理员公开回复的PageResult。Item白名单 `{kind,id,revision,recordId,recordDate,nodeCode,nodeName,glucoseValue,recordedAt,userReply,repliedAt,read}`；kind为GLUCOSE或REPLY，revision是该测量/回复快照的服务端摘要。
- `GET /api/v1/user-reminders/{kind}/{id}`：只读取本人仍有效的提醒详情，已读内容仍可查看；管理员内部备注和处理人不返回。旧测量回复保持关联原快照。
- `PUT /api/v1/user-reminders/{kind}/{id}/read {revision}`：幂等标记本人当前已展示快照。版本已变更返回40900，不清除新提醒；其他用户、已删除记录或已撤回回复返回40400。
- `PUT /api/v1/user-reminders/information/{kind}/read`：用户主动点击“全部已读”，kind为MESSAGE/LIKE/COLLECT/COMMENT/FOLLOW/REPORT；私信和互动以本次读取的最大ID为界，举报固定本次未读反馈的ID和处理时间快照，只更新当前用户对应类别，不顺带标记更晚的新消息或旧举报刚获得的新反馈。
- `PUT /api/v1/community/notifications/{id}/read`：只标记本人该条互动提醒，幂等；无body。原`/notifications/read {kind,throughId}`继续兼容，但新界面不在分类列表加载时自动调用。
- 记录页“提醒与回复”始终保留入口。异常提醒/公开回复支持查看与手动已读，查看对应内容成功后才提交已读；分类入口不会清空类别。社区互动改为打开具体提醒后单条标记已读，保留旧throughId接口兼容。私信打开具体会话后沿用原有已读边界。
- V53新增user_reminder_read保存已读快照；修改测量或更新公开回复会再次变为未读，单纯刷新、重新登录不会重置。已读不删除实测、回复或管理员审计，注销时清理本人已读登记。新增SQL使用MyBatis XML。

## 2026-11-04 异常血糖处理建议保留

保留现有异常处理接口及快照/版本校验：同一recordId的血糖或测量时间被更正时，旧请求返回40900及“血糖记录已更新，请刷新后处理最新数据”；记录不再异常或已删除时保持40400，不允许旧建议自动提交。其他时段新增的独立记录不使当前记录失效。

管理端暂存当前操作员对各条记录的未提交状态、内部备注和用户回复。冲突后保持原输入、提示刷新并禁止用旧快照重提；管理员显式刷新最新详情后恢复输入，使用新快照/版本，由管理员核对后再次提交。已结束事件仍限制状态和内部备注；不可处理时继续展示未提交内容供复制，不写入用户反馈或审计。草稿按管理端账号/后端地址隔离，保存在当前浏览器标签页的临时存储中，刷新页面可恢复，成功提交或主动放弃后清除，24小时到期；无需新增数据库表。

## 2026-11-03 单字找糖友与 C 端单会话登录

找糖友 `GET /api/v1/community/profiles` 的昵称关键词范围改为去空白后 1～32 字；仍使用昵称字面包含查询，保留分页、排除本人/删除/非正常账号及手机号/openid隔离。不将 `%`、`_` 当通配符，不自动返回所有账号。

C端微信、手机号和邮箱登录统一采用后登录替换旧会话：同一事务锁定账号记录，失效该账号旧会话，再创建新会话；失败回滚保留旧登录。继续使用 `user_session`，无需新增表；不同账号互不替换。旧令牌在后续鉴权时失效；存在其他未过期有效会话时返回HTTP401、业务码40101及“账号已在其他终端登录，请重新登录”，普通过期/退出保持40100。管理端登录不变。

小程序统一请求层识别401，只有响应属于当前令牌时才清理账号状态并返回登录页，防止旧请求踢掉新登录；40101在JavaScript错误对象中仍归一化为40100以兼容现有页面，原始业务码保留在body。前台通知轮询可触发失效检查，后台/离线设备在恢复请求后退出，不宣称离线即时推送。

## 2026-11-02 个人负责功能剩余JDBC统一为MyBatis

异常血糖事件、正餐照片读取、周视图推荐吃法预测值汇总、管理端全局待办、英文内容翻译及头像读取的生产数据库访问统一迁入显式MyBatis Mapper。保留原接口、ApiResponse/DTO、SQL筛选和排序分页、日期/ID类型、异常快照/版本/行锁、用户回复隔离及翻译租约语义；图片的对象键、桶、提供方、MIME和归属校验保持。预测分数算法不改，仅替换预测结果汇总的持久化访问。

本次不新增数据库迁移或前端改动。测试继续使用JDBC建表、准备数据及断言，业务调用通过真实MyBatis和Spring事务执行；日期兼容转换不属于直接JDBC访问。既有社区分包、食品缓存V52、反馈和导出MyBatis实现保留。新增statistics/notification/localization Mapper包纳入独立启动扫描；若依适配器沿用现有显式Mapper递归扫描。

## 2026-11-02 食品分类与详情Redis读缓存

`GET /api/v1/food-categories`与`GET /api/v1/foods/{id}`增加Redis旁路读缓存，HTTP路径、参数、响应和404规则不变。分页食品检索及图片二进制读取保持数据库/对象存储原链路。Redis仅缓存公开食品分类和食品详情JSON，不保存照片文件或个人健康数据。

新增V52的`food_catalog_cache_version`单行版本表。管理端新增、编辑、删除分类及食品（含上/下架、审核启用和换图）在原数据库事务中递增版本。读缓存前使用MyBatis读取当前已提交版本，并将库内随机命名空间、版本与资源ID组成Redis键；事务提交后新请求使用新版本，回滚不切换缓存，旧请求迟到回填只能写旧版本键。每次读取仍保留一条轻量版本查询；历史缓存按默认10分钟TTL回收，不使用KEYS扫描。手工SQL或其他程序直接修改食品表时需同事务递增版本或禁用读缓存。

新增`food.catalog-cache.enabled/ttl/key-prefix`配置，默认启用、10分钟、`glucopilot:food:v1`。Redis读写失败回源数据库并短暂退避，缓存格式损坏按未命中处理；数据库业务错误正常返回。已有事务内的读取绕过缓存，避免未提交数据或旧事务快照写入Redis。无需修改前端和已有Redis连接参数；本次不缓存推荐、私信或权限判断。

## 2026-11-02 远端更新与本地分包兼容

合入远端账号注销、官方文章标签与AI模型路由更新。社区注销清理由shared功能中的独立Service和MyBatis Mapper承接；导出注销清理保持MyBatis实现，先删文件再删任务；既有私信、推荐和社区功能分包保持。官方文章预置/自定义标签沿用远端1～3个去重标签规则，不改变远端新增接口契约。

## 账号注销（2026-10-27）

**规则**：仅保留七天可恢复注销（立即注销已下线）。本人发起，管理端不代发起、不代撤销；无资产/权益/订单/会员/券/积分模块，确认页不展示、不拦截、不建空卡片。冷静期内登录**不再静默恢复**：登录只返回拦截码与一次性票据，用户在前端二次确认后调用独立恢复接口。

**枚举**：accountStatus 为 3=已注销、4=已注销可恢复；mode 为 1=立即（历史值，提交接口不再接受）、2=七天可恢复；注销 status 为 0=待执行、1=执行中（历史值）、2=已执行、3=已恢复、4=失败；verifyType/verifyChannel 为 1=短信、2=邮箱、3=微信（wx.login code 现场验证）；前端显式选择 verifyType，1/2 必须已绑定对应联系方式、3 必须是本账号微信；凭据新增 pre_status（0=禁用、1=正常），恢复时按此还原，DISABLED 账号不可洗白。

**接口**（前缀 /api/v1/users/me）
- GET /cancellation：无申请时 cancellation=null，否则含 status、mode、reasonCode、verifyChannel、requestedAt、isolateUntil、executedAt、recoveredAt；另返回 hasPhone/hasEmail/hasWechat 与 phoneMasked/emailMasked，前端据此决定展示哪些验证方式与“验证码将发送至 …”提示。
- GET /cancellation/captcha：无请求体，返回 {ticket,expiresIn=180}；票据一次性、绑定 userId，取票频控用户 20 次/小时、IP 60 次/小时（超出 429）。
- GET /cancellation/precheck：无请求体，只读无副作用，HTTP 恒 200。返回 {canCancel,blockCode,blockMessage,blockReasonCode,isolateUntil,checks[]}；`blockCode` 按顺序判定 CANCELLING(2)→ACCOUNT_CANCELLED(3)→ALREADY_APPLIED(存在 PENDING/RUNNING 凭据或 status=4 兜底)→ACCOUNT_DISABLED(0)→RECENTLY_RECOVERED(最近 recovered_at 在 24h 内)→ASSET_PENDING(钱包/资产/问诊未结清)→ACCOUNT_UNUSABLE(其余兜底)，全部通过时 canCancel=true、blockCode=null。`blockReasonCode` 在 ASSET_PENDING 时非空，取值 BALANCE/INCOME_PENDING/WITHDRAWAL_IN_FLIGHT/RECHARGE_IN_FLIGHT/CONSULTATION_IN_FLIGHT，供前端按原因弹窗与跳转；`isolateUntil` 仅在 ALREADY_APPLIED/CANCELLING 且有凭据时返回（epoch 毫秒字符串）。已有进行中申请时**幂等优先于封禁**，即使账号已被禁用也返回 ALREADY_APPLIED。`checks` 固定 5 项：ACCOUNT_SAFE、ASSET_CLEARED（含可选 reasonCode，阻断时非空）、NO_ACTIVE_APPLICATION、RECENTLY_RECOVERED、CONSULTATION_IN_FLIGHT，前端在说明页条件列表展示未通过项。
- POST /cancellation/code：{channel:1|2,captchaTicket}（均必填，不做旧客户端兼容），服务端先校验通道已绑定、再消费票据、再按用户/IP 日限额发码，返回 {channel,maskedTarget,expiresIn,cooldownSeconds}；手机/邮箱均未绑定返回 400，纯微信账号不应调用（前端不展示手机/邮箱验证）。
- POST /cancellation：{mode:2,reasonCode?,verifyType:1|2|3,verifyCode?,wechatCode?}，提交仅接受 mode=2（mode=1 返回 400「仅支持七天可恢复注销」）；verifyType 必填且必须与实际绑定一致；1/2 走 verifyCode、3 走 wechatCode（code 一次性、换取即消费防重放）；仅 NORMAL 可提交，DISABLED 返回 403「账号已被封禁，请联系客服申请解冻后再注销」；已有 PENDING 幂等返回现状（封禁账号同样幂等返回，不报 403）；钱包/资产校验在消费验证码之前执行，未结清返回 409（message 含具体资产类型，不消耗一次性验证码）；成功后立即失效全部 user_session，accountStatus 置 4，返回 isolateUntil=申请时间+7 天。
- **恢复（独立接口）**：冷静期内登录校验通过后**不建会话、不发 Token、不改状态**，返回 HTTP 409 + `code=40901 NEED_RECOVER_CONFIRM`，`data` 为 `{recoverRequired:true,recoverTicket,ticketExpireIn:300,remainingDays,cancelDeadlineAt,usernameMasked,phoneMasked,recoverToStatus,willStayDisabled}`；`recoverToStatus` 取凭据 `pre_status`（0 或 1），为 0 时 `willStayDisabled=true`。票据存 Redis，5 分钟有效，`GETDEL` 原子一次性消费。
- POST /api/v1/auth/cancel-recovery/sessions：`{ticket}`（必填）。票据即幂等凭据，无需 `X-Idempotency-Key`、无需 `Authorization`。服务端依次执行：消费票据 → 账号行锁 → 账号 CAS（`WHERE account_status=4`，还原 `pre_status`）→ 凭据 CAS（`PENDING→RECOVERED`）→ 同事务写 `USER_RECOVER` 审计 → 撤销旧会话并建新会话。成功返回与登录相同的 `SessionResponse`（含正式 `accessToken`），`recoveredFromCancellation` 恒为 false。票据过期/已用返回 40001「恢复确认已失效，请重新登录」；窗口已过返回 403「注销申请已过反悔期，账号正在清理中」；账号状态已被并发改变且非 0/1 返回 40900。
- `now >= isolateUntil` 时登录同样直接拒绝（403「注销申请已过反悔期，账号正在清理中」），不签发票据、不建会话。
- 验证码 scene=cancel（与登录 login、绑定 bind 隔离消费），60 秒冷却，连续 5 次失败锁定 24 小时（429）；发码日限额用户 10 次/IP 50 次；恢复后 24 小时内不可再次提交注销（不影响正常登录使用）。滑块只作 UX 门槛（拖到最右解锁），服务端不校验偏移、不下发答案，防刷依赖票据频控与失败锁定。

**2026-10-27 变更**：身份验证卡片改为“手机/邮箱验证 | 微信身份验证”双模式，纯微信账号隐藏手机/邮箱 Tab；手机/邮箱模式发码前必须完成滑块解锁并携带 captchaTicket；提交必须带 verifyType；V47 给 auth_sms_code / auth_email_code 增加 scene 列与索引，登录、绑定、注销验证码按 scene 隔离消费。

**2026-10-27 修复**：hasWechat 只认真实微信 openid，手机/邮箱注册写入的 `phone_` / `email_` 占位值不算绑定（GET /cancellation 同理）；前端在 hasPhone/hasEmail/hasWechat 非布尔（前后端版本不一致）时展示“服务版本不兼容”，不再兜底成“未绑定手机号、邮箱或微信”。

**登录拦截**：登录响应含 accountStatus。4 在反悔期窗口内返回 409/40901（不下发 Token，前端弹「账号注销中」二次确认，用户确认后调用 POST /auth/cancel-recovery/sessions；若 `pre_status=0` 则恢复后仍为禁用态）；窗口过期后 4 拒绝登录。0 允许登录但**不可自助注销**，仅可联系客服申请解冻或退出登录（前端弹「联系客服/退出登录」，选联系客服展示联系方式后自动退出）；2/3 拒绝登录。0 会话除 /users/me、/users/me/cancellation 及子路径、退出登录、发码、/app-config 外一律 403。注销后 openid、phone、email 置空释放唯一键，同微信/手机/邮箱再登录为全新账号并重新确认免责声明。验证码 scene 仅支持 login/bind/cancel。24 小时内重复提交返回 409（起算点 recovered_at），该锁定已前置到 precheck 的 RECENTLY_RECOVERED，避免用户填完验证码才被拦截。

**数据处置**：七天冷静期在本会话失效后开始计时，期满（isolateUntil + 安全边际）由后台异步物理删除血糖、饮食、健康档案、AI 会话/消息/记忆/OCR、个人媒体（bizType 1–6）、设置/设备/反馈/导出文件；社区公开内容匿名保留（作者显示“已注销用户”，媒体 bizType 7/8 随内容保留）；点赞收藏保留并计数（沿用 V36 口径），关注/阅读/隐藏/草稿/通知/本人举报删除；私信保留但禁止回复。清理前会重读账号状态，非 CANCELLING/CANCELLED_RECOVERABLE 时跳过（防止双凭据误删已恢复账号）。墓碑时 user_account 置空 openid/union_id/phone/email/last_login_ip、username=“已注销用户”、account_status=3，user_profile 昵称=“已注销用户”、清空头像与签名；is_deleted 必须保持 0，否则全局逻辑删除会使管理端与作者解析查不到。

**2026-11-24 变更**：冷静期内登录不再静默恢复，改为返回 409/40901 + 一次性票据；新增 POST /api/v1/auth/cancel-recovery/sessions 完成确认恢复并签发正式 Token；恢复使用账号 CAS（account_status=4）+ 凭据 markRecovered 双重乐观锁，同事务写 USER_RECOVER 审计；前端改为「账号注销中」自定义二次确认弹窗，放弃恢复不调用后端。

**管理端**：支持 `accountStatus=0..4` 与 `cancelState` 筛选、详情返回注销摘要、状态 2/3/4 拒绝启用禁用；**不提供代发起注销**。代撤销（`POST /admin/v1/users/{id}/cancellation/recover`）已于 2026-12-01 上线，取代此前的 P1 规划：权限 `user:cancel:recover`、仅冷静期内可用（过期 409）、备注必填 8–200 字、仅写 `user_cancel_logs`（`ADMIN_RECOVER`）；**不含同通道核验与二级审批**，如后续需要审批流另立方案。已注销用户健康档案返回空态并提示“健康数据已删除”。

**迁移与前端清理**：V45 新建 user_account_cancellation、openid 放宽为 NULL、chk_ua_status 扩展至 0..4；V46 verify_channel 扩为 1=短信/2=邮箱/3=微信并新增 pre_status 列；V47 为 auth_sms_code / auth_email_code 增加 scene（login/bind/cancel，默认 login）与（目标,scene,is_used）索引，存量按 login 处理。前端提交注销或退出登录后清 isLoggedIn、accessToken、userInfo、glucoseRecords、dataBackup、lastBackupAt、displaySettings、disclaimerAgreed、disclaimerCurrentVersion，保留 apiBaseUrl；dataBackup 含血糖与资料副本，必须清除。

**2026-11-13 变更（注销页改版）**：注销说明页删除“冷静期说明”块（法律信息改由《注销须知》独立页承载），底部改为“申请注销（白底黑字）+ 已阅读并同意《注销须知》”；身份验证从说明页后移为点击后的第二步；点击申请注销先调 GET /cancellation/precheck，按 blockCode 阻断（封禁/24h 锁定/资产/已有申请）；封禁账号禁止自助注销，submit 返回 403，登录拦截改为联系客服 + 退出。无数据库迁移。

## 导出持久化统一为MyBatis（2026-10-29，无HTTP契约变化）

DataExportService的任务、健康记录及PDF文件持久化由JdbcTemplate替换为显式MyBatis Mapper；接口路径、Task/Create字段、用户隐藏与管理端保留规则、请求幂等、24小时额度、PDF快照及旧Excel兼容保持不变。日期及文件BLOB采用类型化映射，锁查询保持Spring事务和禁用缓存选项。无数据库迁移或前端改动。

## 社区按功能分包（2026-10-29，无HTTP契约变化）

后端社区改为 `community/{message,comment,follow,reaction,profile,article,draft,tag,report,notification,recommendation,access,moderation,media,shared}/{controller,service,mapper,dto,entity,support}`，各技术层按需建立。私信、评论、关注、点赞收藏、举报和管理端评论业务有独立实现。原资讯点赞收藏接口 `/api/v1/news/{id}/actions` 由社区reaction功能承接，URL、请求和响应保持兼容；内容模块保留委托入口。只调整Java包及依赖，无数据库迁移。启动前需清理旧包编译产物，避免残留Controller重复注册。

## 管理端推荐管理（2026-10-28）

新增 `GET /admin/v1/community/recommendations/{userId}`，要求admin角色及user:manage权限。以该有效用户的真实阅读权限计算前20名，返回用户摘要、生成时间、候选总数、窗口起点、兴趣向量各标签原始权重/衰减后权重/归一化值、L2范数、前20篇的作者/标签/余弦相似度及兴趣/热度/新鲜度/关注四项得分和总分。每篇附标签层面的用户向量值、文章归一化值及点积贡献，供“查看计算”展示。

管理端与用户端复用同一SQL评分表达式和同一兴趣向量计算函数。按同一数据库只读事务生成诊断快照，不增加浏览、点赞或收藏记录，不展示当前用户不可读、未终审发布或已隐藏的候选。用户选择复用GET /admin/v1/users搜索/分页；无有效行为时返回空兴趣向量及冷启动说明，候选不足20篇时返回实际数量，不填充模拟数据。

## 社区个性化推荐（2026-10-28）

`GET /api/v1/community/articles` 新增可选 `sort=RECOMMEND|LATEST`，默认RECOMMEND；following=true或keyword非空时按LATEST处理。返回原Article分页结构，标签筛选、审核发布、作者有效性、文章受众和用户隐藏偏好继续在SQL排序分页前执行；本人文章和管理员文章接口保持原顺序。非法sort返回40000。

`keyword`（去空白后最多80字）支持标题汉字字面子串，以及标题全拼/声母子串（如 `tang`→「控糖」、`kt`→「控糖」）；昵称条件仍仅字面匹配。多音字取库默认读音，不做分词搜索引擎。

推荐V1复用community_article_view、news_user_action、community_article_tag/community_tag和community_follow，无新表或模型服务。以近30个自然日（含当天）的本人有效行为构建标签兴趣：阅读1、当前点赞3、当前收藏5；按14天半衰期衰减，保留兴趣最高的64个标签并进行L2归一化。已下架、不可读、已隐藏、作者失效文章及停用标签不参与兴趣。按文章启用标签向量计算余弦相似度；综合得分为60×相似度＋15×归一化热度＋15×7天新鲜度＋10×关注作者。热度为min(1,ln(1+点赞数+2×收藏数+0.1×去重浏览数)/ln(101))，新鲜度为1/(1+已发布小时数/168)。同分按发布时间、ID倒序；无兴趣历史时自然回落到热度/新鲜度/关注排序，无标签新文章也能入选。权重为明确规则初值，不是训练或评测结果。

只查询本人行为，不使用手机号、健康档案、私信或跨用户兴趣画像。排序在数据库中对全部可读候选计算后分页，不截取最近若干篇再排序，也不改变总数。推荐根据当次请求数据更新，刷新重新排序，不保证行为变化期间跨页的固定快照；小程序沿用按文章ID去重追加。用户可通过sort=LATEST获取固定规则的最新排序。

## 管理端信息管理（2026-10-28）

“用户与服务 / 信息管理”读取现有 `community_message`，不新增表。两个接口均要求 `admin` 角色和 `user:manage` 权限，沿用管理端认证、ApiResponse、requestId。

- `GET /admin/v1/community/messages`：PageQuery（每页1～100），可选 keyword（去空白后最多80字，按消息正文或双方昵称的字面子串查找）、senderId、recipientId（正整数）、readState（READ/UNREAD）。返回按消息ID倒序的 PageResult。
- `GET /admin/v1/community/messages/conversation/{firstUserId}/{secondUserId}`：两个不同的正整数用户ID，PageQuery分页；返回双方互发的消息，按ID倒序。
- 列表项：`id/senderId/recipientId:string`、`senderNickname/recipientNickname/content:string`、`createdAt`、`readAt`（可空）。账号停用或资料删除不丢弃已有消息，昵称缺失显示“用户 {id}”。不返回客户端请求编号、手机号、openid、Token。
- 仅查询，不代用户发信、修改消息或标记已读；管理员查看不影响小程序未读数。前端支持筛选、分页、全文查看和双方对话查看，始终访问真实接口。

## 私信首次联系限制（2026-10-27）

未关注也可以向有效用户发送第一条私信；对方尚未回复且未互相关注时，同一发送者对同一收件人累计最多一条，不按已读状态或取消/重新关注重置。收到过对方消息属于可回复会话，可以继续发送；双方当前互相关注也可继续发送。取消关注不会删除消息或清空历史额度，原双向会话正常使用。

GET /api/v1/community/messages/{peerUserId} 在原 records/hasMore/nextBeforeId 上增加 sendPermission:{canSend:boolean,following:boolean,mutualFollowing:boolean,state:FIRST_MESSAGE|WAITING_REPLY|OPEN}。本人/对方身份仍校验、其他会话不可读，旧客户端可忽略新增字段。POST同路径仍接收content/clientRequestId、返回原Message；权限由服务端实时校验，等待状态HTTP403/code40301，提示“等待对方回复或相互关注后可继续发信息”。发送时按用户ID顺序锁定有效双方，先处理同clientRequestId的幂等重试，再检查额度并写入；并发不同ID也只允许第一条成功，同ID同内容重试返回原消息、不多占额度。前端按钮不替代后端校验。

聊天页进入及前台轮询刷新权限；首条发送成功即显示等待提示并阻止文本、语音、表情的发送操作。等待时未关注的一方可直接关注，对方回复或互关后恢复发送；刷新失败保留已知状态，新页面无法确认权限时先禁发并提供重试。换账号、离页或旧请求迟到不回填。复用既有community_message/community_follow及账号锁，不新增表或修改旧迁移。

## 2026-10-27 三端集成与迁移顺序

保留已发布的 V42__device_sync_log.sql 与 V43__community_moderation_ai.sql；此前未上传的食品有效名称唯一性迁移改为 V44__food_active_name_uniqueness.sql，SQL 内容及校验和不变。普通 V41/V42/V43 环境正常执行后续迁移即可。仅已应用本地旧食品 V42 的开发库使用 tools/ReconcileFoodMigrations.java：先 audit 精确核对脚本、描述与校验和，再 apply 全库备份、副本演练、事务调整版本登记，补执行正式设备/审核迁移；最后关闭乱序模式验证全部44个迁移。禁止对正常远端历史使用此工具或直接 repair 校验和。本次本机兼容已执行完成，原业务列数据逐表SHA-256一致。

## 本人点赞列表（2026-10-27）

GET /api/v1/community/likes：需当前用户登录，PageQuery 分页，可选 keyword（去空白后最多80字，按标题字面子串匹配）。返回与 /community/collections 相同的 NewsListItem 分页结构；仅查询本人 news_user_action 中 is_liked=1、未删除的记录，并执行文章已发布、作者有效、阅读权限和本人隐藏偏好过滤。取消点赞后移出列表，不返回其他人的点赞；沿用动作记录更新时间倒序及文章ID倒序。复用既有点赞数据，无新增表或迁移。小程序社区快捷入口顺序为关注、我的点赞、我的收藏、信息、找糖友；旧关注爱心图标移给点赞，关注换新图标。点赞列表支持搜索、分页和打开文章，英文展示沿用文章翻译。

## 社区标签管理（2026-10-26）

复用community_tag与community_article_tag；V41只新增固定分类other/其他，不改旧迁移。原有custom_编码标识用户自建标签，其他编码为官方分类，Tag DTO增加type=OFFICIAL|USER（保留code/name）。GET /api/v1/community/tags返回全部启用的官方分类（后台新增即出现，无需已有文章），用户标签仍仅返回当前用户可读的已发布文章所用项；GET tags/mine继续提供本人文章标签。社区官方分类行包含“其他”，选择other筛选直接标记other或任意启用custom_标签的文章，继续执行原文章可见性和隐藏偏好。自建标签不平铺在官方分类行，在“其他”分区展示。

管理端新增GET/POST /admin/v1/community/tags、PUT/DELETE /admin/v1/community/tags/{code}。GET需content:news:list，keyword(≤32字)、type(OFFICIAL/USER)、enabled(0/1)、PageQuery分页返回{id:string,code,name,type,sortNo,enabled,articleCount}。写需admin角色及content:news:edit、当前ops身份，body={name:1～16字中文/字母/数字/空格/_/-,sortNo:0～9999,enabled:0|1}；新编码服务端生成，名称NFKC规范化及不区分大小写查重，不允许客户端指定USER来源。DELETE为幂等停用，保留文章关联；同名已停用标签不可被用户重建，管理员可恢复。other固定保留且不可改名/停用/删除，排序可修改。

写操作使用事务和现有标签表行锁串行验证同名，POST以规范化名称保证重复创建不产生重复项；PUT/DELETE重复目标状态无副作用。用户标签保留原名称，仅支持排序/停用/恢复，避免修改稳定名称编码。文章发布/编辑和草稿保存校验标签仍启用；旧编辑器或旧草稿带已删除标签时明确拒绝并提示重新选择，不静默发布。GET tags/mine增加可选includeDisabled=true，仅返回本人文章用过的停用项并附enabled，供客户端清理本人常用标签缓存，默认仍只返回可选项。客户端进入/下拉/发文页返回重新读取；请求失败不把本地固定分类伪装成可选项，保留重试和用户正文；账号/页面变化丢弃迟到响应。无Mock标签管理，API统一ApiResponse并保留requestId。

## 我的文章视频静态封面（2026-10-23）

新增 `GET /api/v1/community/article-videos/{mediaId}/cover`，C端登录后读取真实视频首帧JPEG，不返回视频流或公开存储地址。沿用原视频的本人草稿/文章归属、发布状态与可见范围、禁用/删除和存储登记校验；缓存命中也重新鉴权。成功为二进制 `image/jpeg`，`Cache-Control: no-store`、`X-Content-Type-Options: nosniff`，保留X-Request-Id；失败继续统一ApiResponse，禁止用占位图冒充成功。

服务端用FFmpeg从现有视频按需提取最长边480像素的首帧，缓存仅在内存中限量保存，可由原视频重建，不改原文件或媒体登记、不新增数据库表。解码只读本地临时文件，限定并发/超时/输出大小，临时文件结束清理。运行环境须提供FFmpeg（Docker内置，本地通过私密环境变量FFMPEG_PATH指定可执行文件，默认ffmpeg）。小程序“我的文章/草稿箱”优先展示视频静态封面及播放标识；无视频则保留图片封面，卡片沿用查看/编辑跳转，不在列表播放或下载原视频。

2026-10-26：社区列表视频复用同一首帧接口，进入列表先请求JPEG并显示播放标识，点击后才下载原视频并在原位播放。下载期间保留封面及加载提示，播放器使用同一临时图作为poster；无新增接口、公开对象URL或数据库字段。封面文件仍由封面组件管理，隐藏/卸载/切换媒体及账号时清理；离开列表暂停并清理原视频，返回时恢复首帧。

## 关注与收藏搜索、编辑部测试账号（2026-10-23）

GET /api/v1/community/following 增加可选keyword（去空白后最多32字，允许单字），仅按本人已关注对象的展示昵称搜索；GET /api/v1/community/collections 增加可选keyword（最多80字），仅按本人可读收藏文章标题搜索。空串恢复全部；字面子串匹配，不解释SQL通配符，分页total/pages与筛选一致，不搜索手机号/openid。身份、文章权限和个人隐藏规则不变。

编辑部绑定普通C用户后，旧b发布者资料路由返回对应u用户身份，旧b关注可读取为该用户已关注；关注操作写入规范u键并撤销旧别名，避免重复关注/无法取消。经用户选择，本机开发库分配测试手机号注册编辑部，关联原编辑部与原已审核文章，合并既有关注而不制造新关注提醒；不新增生产演示账号或固定验证码，手机号登录继续使用正常一次性验证码。

## 英文阅读与英文显示名（2026-10-22）

POST /api/v1/localizations/en，鉴权，body={items:[{kind:"ARTICLE_PREVIEW"|"ARTICLE_BODY"|"PROFILE_NAME",id:string}],retry?:boolean}；每批最多20项，ID保持字符串，文章用资讯newsId，资料用u/b公开key。仅服务端按ID读取原文，不接受客户端自带原文/提示词。每项返回{kind,id,status:"PENDING"|"READY"|"FAILED"|"UNAVAILABLE",source:{title?,summary?,body?,nickname?},translated:{...},sourceHash:string}。文章预览只含标题/摘要，正文单独请求；返回原文用于客户端精确核对后显示，失败显示原文和可重试提示。单项无权/不存在统一UNAVAILABLE且不返回source/hash，不能通过译文缓存读取隐藏、私密、撤审、删除或无权文章。

按当前用户的阅读权限每次核查后才读缓存。翻译后台排队，PENDING可每2秒重查同接口，重复请求合并；显式retry才重试FAILED且有短暂冷却。V39持久缓存按kind/id/原文SHA-256/en版本隔离，修改文章或昵称自动失效；只写缓存，不改原稿、昵称、发布状态或互动数据。英文昵称采用稳定英文翻译/拉丁字母显示名，中文原名在资料卡保留；相同ID与原文复用结果。AI仅调用不带聊天记忆和工具的独立翻译客户端，保留数值/单位及原文语义，富文本标签与地址不交模型改写。

2026-11-24 英文文章响应优化：正文使用独立有界队列，不被列表标题或昵称任务占满；正文翻译文本支持最多120000字符，按原顺序分批、每篇最多两批并行，完整校验后写入同一缓存。详情页优先提交正文及标题，等待PENDING结果时每800毫秒复查，其他列表保持每2秒复查。接口及权限规则不变；失败仍展示原文并提供重试，不将未完成的译文标为READY。

2026-11-24 问诊英文阅读：同一接口新增CONSULTATION_PREVIEW、CONSULTATION_DETAIL、CONSULTATION_REPORT，id均为问诊ID。PREVIEW只翻译title；DETAIL包含symptoms/glucoseNote/medicationNote，每次读取前须确认当前用户detailsVisible；REPORT包含assessment/medicationAdvice/followUpAdvice，每次读取前须确认report.access=UNLOCKED。原文仅从ConsultationService.detail的授权投影读取，未解锁、非参与者、被撤销医生资格或不存在的私有对象返回UNAVAILABLE且不返回source/hash/translated，即使已存在译文缓存也不能绕过权限或付款。译文不覆盖原稿、编辑表单和聊天原话，按原文与提示词版本复用缓存；通用AI翻译审计不返回问诊隐私缓存。V97仅扩展翻译缓存kind约束，不修改现有问诊及钱包业务数据。

模型内部输入为扁平字符串字典，内容类型单独放在系统说明中；返回必须为同键的扁平译文字典，避免模型将kind/strings外壳一并返回导致误判失败。内部修正不改变用户端请求/响应或缓存表结构；缓存格式按版本隔离，旧失败记录保留，新版本自动重新排队，不要求用户手工清库。

实际文章兼容修正：仅显式中文章节编号（如“一、二、”）允许转为对应阿拉伯编号或英文词，原有阿拉伯数值/剂量仍必须完整、按序保留。使用模型JSON输出模式，只读取请求的译文字段，忽略额外说明字段；缺字段、JSON格式或内容校验失败最多重新生成一次，仍不合格则失败，不拼凑原文与译文。多文章合批失败时按单篇降级处理，不让一篇异常阻断其他文章；缓存格式en-v3自动重建旧版本失败结果，权限与公开HTTP契约不变。

## 用户端设备管理集成（2026-10-21）

合入GitHub设备实现：GET /api/v1/devices返回本人未删除的设备列表（含停用项）；POST /api/v1/devices/bind接收{deviceSn,provider,deviceName?}，SN最长64、名称最长64、provider属于既有DeviceProviders。返回{id,deviceSn,deviceName,provider,deviceStatus,lastSyncAt,bound:true}，空闲SN可认领，本人重复请求不新增档案，他人占用返回409，停用设备不由自助绑定重新启用。POST /api/v1/devices/{id}/unbind仅本人操作，明确清空user_id并保留档案，不能改变他人归属。沿用user_device，无新增迁移。

前端待适配登记仍只保存在当前登录会话；确认绑定后才进入持久化设备列表。设备状态区分“已绑定 / 已停用”和同步时间，不以最近同步推断真实在线状态。当前小程序没有厂商授权或真实设备拉取链路，因此设备页仅刷新服务端状态，不调用defaultMockReadings或写入模拟血糖；既有设备原始报文同步接口不变。显示适配器来源名称，不向用户呈现provider字段等实现说明。

## 社区资料、浏览量与可见范围（2026-10-21）

编辑部文章兼容：community_managed=1且已终审PUBLISHED的文章，发布身份可以是正常用户，或author_user_id为空、cms_news.blogger_id指向已启用且未绑定用户的编辑部。编辑部身份不需要伪造C端账号；普通用户作者缺失/禁用/删除时不能借编辑部身份绕过校验。待审核、未发布、未来发布时间、私密/指定好友及本人隐藏的过滤继续生效。此修正仅调整读取条件，不修改原文、作者、审核记录或数据库结构。

本人GET /users/me增加phone原号码（仅本人鉴权响应），profile增加bio；PATCH /users/me/profile支持bio（最多160字，空串清空）。公开资料只展示昵称、头像、签名，不公开手机号；communityKey继续作为内部路由身份，用户界面不再展示社区号，用户搜索按昵称进行。

GET /community/friends按PageQuery返回当前有效、互相关注的用户Profile页，可选keyword昵称筛选。投稿Submit与草稿Payload增加visibility（PUBLIC/PRIVATE/FRIENDS）及viewerIds:string[]（最多50个不重复的有效互相关注用户ID）；FRIENDS必须至少选择1人，其他模式必须为空。新投稿默认PUBLIC，旧客户端修改时未提供visibility保留原权限。草稿保存这些设置并在发布事务中应用，发布仍需AI初审及管理员终审。

Article增加viewCount、visibility、visibilityRevision、viewerIds（名单只返回给作者，其他人为空）。PUT /community/articles/{id}/visibility {visibility,viewerIds,revision}仅作者可改，支持公开、仅自己和指定互关好友；不修改正文或绕过审核，revision为权限版本（旧文章默认0）。失效版本409；不能查询或修改他人权限。朋友名单校验当前互关关系，取消任一方向关注后不再具有好友可见权限。

POST /community/articles/{id}/views无body，验证当前用户具有阅读权限后记真实浏览，按文章+登录用户+自然日去重；作者本人不计数，返回{viewCount}。列表和详情均展示真实计数，历史文章从0开始，不伪造浏览。

PUT /community/articles/{id}/hidden {hidden:boolean}幂等保存本人的减少展示偏好；前端菜单显示“举报 / 减少此类内容”，隐藏成功后从本人列表移除。ARTICLE举报成功同事务保存本人隐藏，取消举报表单不隐藏。隐藏不影响其他用户、文章全局状态或管理员审核。

V38增加文章权限、指定读者、浏览去重、本人隐藏表和签名/草稿权限字段。社区/作者/收藏/旧资讯列表、文章详情、评论回复、点赞收藏、图片视频及互动通知都按阅读权限过滤；无权统一404，不通过媒体或旧接口绕过。管理员保持原审核权限，可检查待审及私密投稿。

## 本人举报反馈（2026-10-21）

GET /api/v1/community/reports/mine 按PageQuery返回本人举报页；GET /api/v1/community/reports/{id}返回本人举报详情。字段为id、targetType、targetId、targetTitle、reason、details、state、resolution、resolutionNote、createdAt、resolvedAt、feedbackRead。目标标题在新举报提交时保存快照；旧数据仅显示类型及编号。返回不包含管理员ID、他人举报或私信/评论原文；文章下架后本人仍能查看处理结果，不能借此重新读取下架正文。非本人或不存在的ID统一404。

PUT /api/v1/community/reports/{id}/read 无body，幂等标记该条已处理举报的反馈已读；只限本人，不会顺带标记后来到达或其他举报。待处理举报不标已读。管理员既有POST /admin/v1/community/reports/{id}/resolve仍要求管理员身份和写权限、锁定OPEN记录、填写处理说明；提交处理与反馈状态在同一事务内生效，重复处理仍409。

GET /community/information/summary增加reports（本人未读处理反馈数）、latestReportId（用于提醒游标）；total包含reports。记录页“提醒与回复”在有未读处理反馈时显示“举报反馈”，点击进入本人举报列表；列表/详情中的反馈阅读成功后刷新全局未读。管理员说明直接展示给举报人，管理端须明确此用途。沿用5秒前台轮询，不发送外部消息。

V37仅为community_report增加target_title、feedback_read_at和本人反馈查询索引，不回填伪造的管理员反馈、不修改旧处理结论；已有已处理举报作为未读反馈可查看。

存储故障区分：MinIO明确返回NoSuchKey/NoSuchObject时视为对象缺失；连接中断、超时、鉴权或服务错误返回500业务错误“文件存储暂时不可用，请稍后重试”，不能将其误报为未上传/不存在。食品配图登记同时保存bucket_name，已有永久图片业务地址不变。

## MinIO 头像稳定读取（2026-10-21）

AVATAR（bizType=1）登记返回稳定的相对fileUrl `/api/v1/media-files/avatars/{mediaId}`，其余上传凭证/直传/登记字段不变。PATCH /users/me/profile仍限定本人可用头像，兼容已有登记绝对URL；新提交统一保存稳定头像路径，临时文件不得提交。

GET /api/v1/media-files/avatars/{mediaId}返回公开头像图片（二进制image/jpeg、image/png、image/webp或image/gif，与头像上传白名单一致；Cache-Control:no-store、X-Content-Type-Options:nosniff）；只读取正常账号所属、未删除且可用的AVATAR媒体，禁用/删除/非头像/账号停用返回404。该入口不公开桶或其他业务图片；MinIO/OSS桶保持私有，由后端按登记对象键读取，不保存临时签名下载URL。前端将稳定相对路径解析到当前API地址，保持头像展示与上传登记身份分离。

local迁移到团队MinIO时先备份，按原storageKey复制并比对字节摘要，确认目标完整后更新对应media_file的桶定位及匹配的个人头像路径；保留媒体ID、业务归属及原文件。目标桶确认前不切换正在使用的存储配置。

## 个人头像与草稿修复（2026-10-20）

头像沿用现有上传协议：bizType=1，取凭证、PUT文件、登记完成后，以登记返回的fileUrl调用PATCH /users/me/profile。手机临时路径/本地持久文件路径不能作为avatarUrl提交；未修改头像时省略avatarUrl，清空时传空串。上传期间不能保存资料，失败保留原头像，账号变化或页面销毁后忽略迟到结果。后端继续校验当前用户的可用AVATAR媒体，不放宽所有权。
草稿读取兼容Connector/J对DATETIME返回LocalDateTime及其他驱动返回Timestamp，保留原本的本地时间值，不强制类型转换。草稿保存经真实JSON绑定、版本校验和数据库写入验证，失败不能显示已保存或丢弃内容；不调用血糖同步接口。设置移除手工Mock血糖同步入口。

## 回复、投稿媒体与用户主页（2026-10-20）

POST /api/v1/news/{id}/comments/{targetId}/replies 明确绑定回复目标，body沿用content/clientRequestId，服务端以路径目标构造CommentRequest；不支持此路由时客户端不得降级为顶级评论。返回的rootCommentId/replyToCommentId用于原线程展示。
GET /api/v1/community/profiles/{key}/articles 按PageQuery返回该用户/发布者已公开且审核通过的Article页，不含草稿、待审或已下架内容。GET /community/tags/mine 返回本人投稿中使用过的标签；客户端另按用户ID保存最近添加的标签（包括尚未投稿的），仅作为可选项，不自动选中。
投稿/草稿增加可选videoMediaIds（最多1个），Article和Draft增加videos:[{mediaId}]。最多6图+1视频；按2026-12-11规则，无论是否附带媒体，发布正文均至少20字，标题和1～3个标签仍必填。视频走bizType=8，仅MP4，单文件不超过20MB，客户端选取时限制60秒。V35扩展媒体类型、增加草稿video_ids；已发布/草稿媒体权限与图片一致。GET /api/v1/community/article-videos/{mediaId} 和 GET /admin/v1/community/articles/{id}/videos/{mediaId} 返回鉴权MP4二进制；客户端下载为临时文件播放，管理员以鉴权Blob播放。视频不得经匿名local-objects接口访问；AI初审只审文字，管理员需查看媒体后终审。
私信支持下拉刷新，不重复消息，不清空已加载历史；双方头像跳转公开用户主页，用户主页只含公开资料与已发布内容。

## 草稿箱、信息中心、真实导出与用户详情（2026-10-20）

发布按钮保持AI初审+管理员终审，返回待审状态，不绕过审核。草稿独立存储于V34 community_article_draft，不进入公开列表或审核队列：GET/POST /api/v1/community/drafts，GET/PUT/DELETE /drafts/{id}，POST /drafts/{id}/publish。写入title/body/tagCodes/customTags/imageMediaIds可为空（标题80/正文8000/标签合计3/图片6），需clientRequestId；修改需revision，创建按用户+请求标识幂等。可以携带sourceArticleId/sourceRevision保存已有文章的修改草稿，保存不改变线上版本；发布时验证原文章版本。发布请求{revision,clientRequestId}使用存储的内容，校验完整发文要求，同事务投稿/关闭草稿，重复发布只返回同一篇文章。草稿仅本人可读写，列表不返回他人草稿或密钥。

发布请求成功即从草稿箱移除，不等待AI或管理员审核结果；审核拒绝也不恢复旧草稿，用户从“我的文章”修改并重投。关闭保留服务端幂等记录，失败的发布不关闭草稿。编辑页返回时若存在未保存的文字、标签或媒体变化，提示“内容尚未保存，要先存为草稿吗？”，提供“确定返回 / 存草稿”；选择保存须成功后才返回，失败保留编辑内容。

V34 community_notification持久化真实互动：LIKE/COLLECT/COMMENT/FOLLOW，参与者取登录身份，自己给自己互动不提醒；点赞/收藏/关注幂等设置不重复产生提醒，取消清除对应提醒，重新操作可产生新提醒。评论同时通知文章作者和被回复者，去重且排除本人。旧数据不伪造为新提醒。读取时过滤停用账号、删除/下架文章及不可见评论线程。

评论通知定位（2026-10-23）：COMMENT通知点击携带既有newsId/commentId进入文章评论定位，不只打开文章顶部。新增 `GET /api/v1/news/{id}/comments/{commentId}/context`（C端登录），返回 `{ commentId, root: Comment }`。验证文章可读、目标评论及根线程可见，跨文章/删除/禁用作者/私密无权均统一404；root含默认前三条回复，目标为后续回复时额外包含该目标，单次最多四条，不扫描全部评论。原回复afterId游标保持前三条的连续位置，之后分页不跳过中间回复。小程序合并目标根线程与常规分页，展开目标回复，待文章/评论节点就绪滚动到对应DOM并浅色高亮；离页/账号变更丢弃旧响应，删除/不可见给明确提示，网络失败可重试。无需数据库迁移，其他互动通知入口保持既有行为。

GET /api/v1/community/information/summary返回{messages,likes,collections,comments,follows,total,latestMessageId,latestSenderId,latestNotificationId}，仅当前用户未读。GET /community/notifications?kind=LIKE|COLLECT|COMMENT|FOLLOW&pageNum=&pageSize=返回本人提醒页，含id/kind/actor公开资料/newsId/newsTitle/commentId/content/createdAt/read；PUT /community/notifications/read {kind,throughId}只标记本人该类别且ID<=已加载范围。信息入口包含私信、点赞、收藏、评论、新关注我的；记录页提醒与回复仅显示非零的提醒项，无内容时隐藏入口。前台5秒轮询，后台停止，不申请微信订阅推送。

真实导出复用data_export_task及data_export_file（2026-10-23更新为PDF）。POST /api/v1/data-export-tasks {startDate,endDate,clientRequestId}创建本人任务，范围最多366天且不包含未来日期，幂等ID相同参数返回原任务；GET /data-export-tasks返回本人历史。GET /admin/v1/exports按状态/用户关键词分页；POST /exports/{id}/generate生成真实未删除血糖/饮食/体征记录（每类最多20000条，超出明确失败，不截断）；体征含血压（收缩/舒张同一读数）、心率、血氧、体重和睡眠，不写入厂商外部ID；历史XLSX快照转换不补体征。完成文件为固定快照，重复生成已完成任务不改文件。POST /api/v1/data-export-tasks/{id}/generate仅本人；GET两端对应/{id}/file下载，C端限定本人、后台需export:task:manage，成功为application/pdf、附件名.pdf、no-store及nosniff，错误为ApiResponse。新任务PDF二进制写入data_export_file，并在管理端同一任务列表显示用户、日期、状态、条数及完成时间；不需要新建重复的后台任务。历史XLSX快照按原存储内容转换成PDF下载，不重新查询当前记录、不覆盖原快照。中文字体内嵌、表格跨页重复表头，空数据明确显示无记录，未展示/未生成的统计不虚构。任务日期读取兼容LocalDateTime/Timestamp和LocalDate/Date；失败可重试、保留错误状态，不提供公开文件URL。

GET /admin/v1/users及GET /admin/v1/users/{id}需user:manage，增加真实phone（可空），保留phoneMasked；详情返回用户公开/账号字段、状态、注册/活跃时间、真实记录数量和达标率，不返回密码/openid/session凭据。手机号未绑定时如实显示未绑定，不伪造微信手机号；健康档案仍走独立health:archive:view权限。

## 私信提醒、语音表情及文章配图（2026-10-20）

GET /api/v1/community/messages/unread 返回 {unreadCount:number,latestMessageId:string|null,latestSenderId:string|null}，只计当前有效用户收到的、发送人仍有效的未读消息，跨全部会话统计。小程序前台每5秒查询，后台暂停；在社区及我的私信入口显示非零角标，新消息显示不含正文的站内提示；正在阅读同一聊天时不重复提示，读到的消息按原throughId接口标记已读。无未读不显示0，不申请微信订阅消息。

私信语音复用POST /api/v1/speech-transcriptions：切换按住说话、松开识别、可修改/重录，确认后才调用原私信发送接口；识别文本和表情合计仍限1000字，发送失败保留草稿和幂等ID。

V33新增community_article_image(news_id,media_id,sort_no)。投稿/修改增加可选imageMediaIds:string[]，最多6张、顺序保留，不允许重复；图片走原上传凭证→PUT→登记，新增MediaBizType.ARTICLE_IMAGE=7，单张最多5MB，服务端验证当前用户所有、可用、未删除及图片MIME。文章列表/详情追加images:[{mediaId}]；旧文章为空。图片与正文/标签同事务保存，幂等比较包含图片及顺序，任何编辑重新初审与终审。

GET /api/v1/community/article-images/{mediaId} 为需登录的二进制图片接口（成功image/*，错误ApiResponse），只允许图片所有者，或已终审发布且未删除的文章所引用的图片；GET /admin/v1/community/articles/{id}/images/{mediaId} 需content:news:list并验证当前文章确实引用。两者不返回存储密钥/永久公开地址，Cache-Control:no-store；客户端带会话下载到临时文件，离页清理，管理员使用带鉴权的Blob。正文配图可预览/删除，按选择顺序展示于正文后；审核页同时展示配图并提醒管理员核验图片，现有AI初审仅审核文字，不宣称图片已通过AI审查。

## 评论回复与显示（2026-10-20）

V32在community_comment新增reply_to_comment_id及root_comment_id（旧顶级评论为空），不改已有正文或身份。POST /api/v1/news/{id}/comments增加可选replyToCommentId，服务端验证目标属于同一篇可见文章、评论和根评论可见，用户身份取会话；幂等标识同时校验正文与回复目标。支持回复评论或回复已有回复，统一归入最初的根评论。

GET /api/v1/news/{id}/comments继续按pageNum/pageSize查询顶级评论，total/pages表示顶级评论数量；每项追加rootCommentId、replyToCommentId、replyToAuthor、replies（首3条按ID正序）、replyCount、replyHasMore、replyNextAfterId。GET /api/v1/news/{id}/comments/{rootId}/replies?afterId=&pageSize=10返回records/hasMore/nextAfterId，验证文章、根评论及当前用户，不能跨文章读取。文章commentCount统计可见顶级评论与回复；根评论被删除或作者停用后整串不再公开，删除中间回复不删除其他人的回复。回复目标已删除时不泄露其正文或资料。

列表沿用author公开昵称/头像；小程序在正文下显示刚刚/N分钟前/N小时前/N天前，右侧为加粗回复入口。相对时间按服务端Asia/Shanghai无偏移时间解释，展示层不改服务端原始createdAt；私信等既有时间显示不变。

## 社区投稿、分类与审核（2026-10-20）

自定义标签补充：投稿/修改请求增加可选customTags:string[]，预置标签仍用tagCodes，合计去重后1～3个。自定义标签去掉前导#并规范空白，1～16个中文/字母/数字/空格/下划线/连字符；与已有标签同名时复用，按规范名称生成稳定code，同一名称并发创建不重复，停用标签不可绕过。写入文章、标签及关联同一事务，重试保留原请求标识。标签接口固定展示六个预置分类及已有已发布文章使用的自定义标签，未审投稿的新标签不提前出现在公共分类导航。按用户之前选择新增约14篇有来源的原创科普文章，六类均覆盖，先以AI_PENDING进入审核，publish_status=0，不直接公开，不伪造AI通过或终审记录。

初审队列默认启用（community.moderation.enabled可关闭），每次领取一个待处理版本，事务内锁定领取、事务外调用配置的文本模型；45秒调用超时、超过3分钟未完成的任务转为AI_ERROR，可显式重试。通过只到PENDING_ADMIN，拒绝到AI_REJECTED；结果必须与当前revision及AI_REVIEWING状态一致，旧版本或重复结果不回写，不修改公开状态。未配置可用文本模型、无效JSON或外部失败不自动通过，不回显密钥或上游原始错误。文章详情和列表中的已关联真实用户发布人统一为u{id}，官方编辑部保留b{id}。

管理端文章管理补充：管理端唯一文章列表入口为「社区文章管理」(/content/community，原文章管理审核列表样式)，数据源为 GET /admin/v1/community/articles（默认列出所有未删除的官方资讯及社区投稿，不默认只看待终审）。支持 status、source=OFFICIAL/COMMUNITY、keyword（标题或发布人昵称，最多80字）、pageNum/pageSize。列表与详情追加 source；author 返回发布人的公开昵称与社区号，不返回手机号、微信标识或密钥。官方旧文章按 cms_news.publish_status 映射 DRAFT/PUBLISHED/HIDDEN，投稿按真实审核状态展示；createdAt 回退到原文章创建时间。列表左侧展示文章 ID，行操作含编辑/下架/删除：官方编辑与下架/删除走 /admin/v1/news；社区投稿「编辑」打开详情抽屉继续 AI 初审及管理员终审，已发布投稿下架走 review(HIDE)，删除复用 DELETE /admin/v1/news/{id}。/content/news 列表入口取消并重定向至社区列表，新建/编辑隐藏路由仍走 /admin/v1/news，不可混用官方编辑接口绕过审核。POST/PUT /admin/v1/news 以 tagCodes（已启用标签 code）与可选 customTags（自定义标签名，规则同社区投稿）替代原必填 channel，合计去重后 1～3 个；服务端写入 community_article_tag，cms_news.channel_code 固定为 4（兼容存量按频道拉资讯的 C 端接口）。列表与保存响应 NewsItem 追加 tags:[{code,name}]；channel 字段可继续回传展示名但管理端不再采集。管理端编辑页支持从标签库多选，也可自行输入新标签。

复用cms_news及点赞/收藏、community_follow、community_comment、community_message；迁移V31新增community_article、community_tag、community_article_tag、community_report、community_moderation_log，cms_news.community_managed标识需走审核的投稿。关注表已在V29建立，不另造重复表。文章为纯文本，标题1～80字、正文20～8000字、标签1～3个，标签包含饮食控糖、1型糖尿病、2型糖尿病、药物科普、运动管理、日常管理。

用户接口均需当前C端身份：GET /api/v1/community/tags；GET /community/articles（tag、following、keyword及pageNum/pageSize，路径均带/api/v1，下同）；POST /community/articles（title、body、tagCodes、clientRequestId）；GET /community/articles/mine；GET/PUT /community/articles/{id}（修改带revision）；POST /community/articles/{id}/retry-ai（已停用用户重试，返回FORBIDDEN，初审异常由管理员处理）；POST /community/reports（targetType=ARTICLE/COMMENT/USER/MESSAGE、targetId、reason、details、clientRequestId）。重试客户端标识不得变更正文，返回原记录；用户只能修改自己的文章，发布后修改立即撤下并重新审核，版本号防止覆盖。举报消息时必须是消息双方之一，不返回其他人的私信。

文章状态AI_PENDING→AI_REVIEWING→PENDING_ADMIN/AI_REJECTED/AI_ERROR，最终只有管理员通过→PUBLISHED；驳回REJECTED，下架HIDDEN。AI调用在数据库任务领取后进行，失败绝不自动放行，超时任务可回收；编辑版本变化后旧AI结果不能回写。AI只做初审，涉及保证治愈、个体处方剂量、明显危险建议/广告等给出拒绝建议；内容视为待检查数据，不能覆盖审核系统指令。管理员批准必须基于当前版本且初审通过，审核日志保留版本、意见及操作人。

运营接口GET /admin/v1/community/articles（status/pageNum/pageSize）、GET /articles/{id}、GET /reports要求content:news:list；POST /articles/{id}/review（revision、decision=APPROVE/REJECT/HIDE、note）、POST /articles/{id}/retry-ai、POST /reports/{id}/resolve（action=DISMISS/HIDE_ARTICLE/HIDE_COMMENT/RESOLVE、note）还要求管理员角色和content:news:edit。旧资讯编辑/发布/删除接口不得绕过投稿审核。公开资讯详情、互动及社区列表都必须验证投稿已终审发布；未发布内容仅作者与有权限运营可读。举报处理按目标精确下架文章/隐藏评论，不自动封禁用户或删除私信。

每篇文章的tags返回code/name；社区按标签或关注作者筛选并服务端分页，关注作者使用唯一公开社区号u{id}。预置约14篇原创科普示例，保留参考来源、标注为示例，采用唯一seed_key幂等导入；按用户选择先待审核，绝不冒充管理员已终审或已公开。

本文件是 `xiaoyejinjier/GlucoPilot-backend` 的权威契约。本文历史路径中的 `frontend/` 指独立仓库 `GlucoPilot-frontend` 根目录，`admin/` 指 `GlucoPilot-admin` 根目录，`backend/` 指本仓库根目录；拆仓不改变接口路径或响应格式。

## 双账号身份与私信发现（2026-10-19）

`GET /users/me`新增`communityKey:string`，固定为`u{当前C端userId}`；公开社区号用于复制、精确查找对方，不是登录凭据。小程序“找用户”输入社区号时调用已有`GET /community/profiles/{key}`，输入昵称仍走原搜索接口；不接收客户端伪造的senderId。私信列表首屏及聊天页前台每5秒刷新，离页停止。

`POST /auth/wechat/sessions`请求/响应保持不变。新增`wechat.login.mode=auto|wechat|mock`：auto有完整AppID/AppSecret时使用微信服务端code兑换，缺配置仅在dev/test且非prod时沿用原Mock；wechat模式缺配置明确拒绝登录，不退回模拟身份；mock模式只允许dev/test且非prod，生产禁止Mock。配置`WECHAT_APP_ID`/`WECHAT_APP_SECRET`仅在服务端；两个微信的真实openid对应不同用户，同一微信换code仍复用原账号。openid/unionid/session_key不返回小程序，不记录凭证、完整URL或微信响应；超时不自动重用code重试。

本次不迁移、合并或覆盖已有Mock用户与健康数据；真实登录会按真实openid查找/创建账号。手机实际登录须使用同一个已配置的小程序AppID；测试号/无AppSecret不能当成已通过真实微信身份验证。手机号当前仍沿用验证码日志实现，本次不伪装已接入短信网关。

## 社区互动与用户私信（2026-10-19）

继续使用现有资讯，不增加用户发帖。V29增加发布者、关注、评论和用户私信表，cms_news增加blogger_id默认1；旧资讯统一归属“社区编辑部”，不把后台created_by推断为C端身份。公开资料key为b{发布者ID}或u{用户ID}；资料只返回key/userId（可空）/nickname/avatarUrl/bio/followed/isSelf，不返回手机号、openid、健康资料。发布者仅在显式关联有效C端user_id时可接收私信；评论者可关注并发私信。不可关注自己，不可给自己发私信，禁用/注销/删除账号不可互动或被检索。

除原有公开资讯列表/详情外，下列接口全部要求C端登录，统一ApiResponse及X-Request-Id；pageNum从1开始、pageSize默认20且最多50，列表统一PageResult。详情增加author公开资料和commentCount；PUT /news/{id}/actions沿用liked/collected布尔目标状态，文章行锁保证并发计数不丢失。

| 方法与路径（均在/api/v1下） | 请求/响应 |
| --- | --- |
| GET /community/profiles?keyword= | 昵称精确/包含搜索，至少2字、最多32字；只搜有效用户公开资料，不按手机号检索 |
| GET /community/profiles/{key} | 公开资料、关注状态、是否本人 |
| PUT /community/profiles/{key}/following | `{following:boolean}`；幂等设置关注状态，返回最新资料 |
| GET /community/following | 本人关注的有效发布者/用户资料列表 |
| GET /community/collections | 本人收藏且仍已发布、未删除的资讯列表，字段兼容news列表 |
| GET /news/{id}/comments | 最新在前的评论页，字段id/content/createdAt/author/mine；仅已发布资讯 |
| POST /news/{id}/comments | `{content,clientRequestId}`，去空白后1～500字；客户端生成8～64位字母数字/横线/下划线幂等ID；同用户同ID同参数重复提交返回原评论，不同参数40900 |
| DELETE /news/{id}/comments/{commentId} | 只允许本人删除，重复删除成功；他人评论40400，逻辑删除 |
| GET /community/messages | 本人的私信会话列表：peer公开资料、lastMessage、unreadCount；按最新消息ID倒序 |
| GET /community/messages/{peerUserId} | 本人与指定用户的消息页，beforeId可选独占游标、每页最多50，页内时间正序；`{records,hasMore,nextBeforeId}` |
| POST /community/messages/{peerUserId} | `{content,clientRequestId}`，去空白后1～1000字；唯一键(sender_id,client_request_id)防重复，重复同参数返回原消息，不同接收者/正文40900 |
| PUT /community/messages/{peerUserId}/read | `{throughId:string}`；只标记该对方发给本人的且id<=throughId的消息已读，不把晚到消息误标已读 |

私信仅文本，支持WebSocket实时发送/提醒及HTTPS历史查询；协议详见2026-11-23增补。连接不可用时5秒兜底刷新，正常聊天30秒核对；等待回复时保留5秒权限检查，退后台/离页停止页面刷新。发送失败保留原文及幂等ID供重试，不自动重发，不显示虚假成功。所有查询以登录身份限定发送/接收双方，客户端不能指定senderId；第三人不可读、不可标已读。消息/评论正文不进入访问日志，不把私信内容放系统通知或公共资料；未知异常仍50000，参数40000、失效目标40400、幂等冲突40900。读取分页与标已读幂等；新增写请求以body.clientRequestId作幂等键，无需另外X-Idempotency-Key。

本次仅编写迁移与测试，不对真实数据库执行DDL。需配套后端构建、V29正常迁移后与两个不同C端账号真机验收；dev固定openid时两个客户端会是同一用户，不能用作双账号验收。

## 接口路由错误（2026-10-19）

通过鉴权后，未注册的接口返回 HTTP 404 / code=40400，message 为“接口不存在，请确认后端版本与请求地址”；已有路径不支持所用 HTTP 方法时返回 HTTP 405 / code=40500，并保留 Allow 响应头。两者继续使用 ApiResponse 和 requestId，不再落入 50000“系统异常”。业务资源不存在仍沿用原有 40400 语义；真实未处理异常仍返回 50000。

## 小语语音转文字草稿（2026-10-16）

`POST /api/v1/speech-transcriptions`：C端登录，普通JSON响应`ApiResponse<{text:string}>`，沿用requestId。请求为`{audioBase64:string,format:"mp3",durationMs:number}`，只接受纯Base64（不带data URI前缀）、MP3（含文件头校验）、原始文件最多512KiB；durationMs为500～60000整数，小程序录音强制60秒停止。Base64最长699052字符。

此接口仅转写，不创建会话、不写聊天消息、不保存音频。小程序展示可编辑的文字，必须由用户明确点击“确认发送”，才调用已有2.24文本发送和2.25流式回复（msgType=1），不使用尚无ASR补全支持的msgType=3。录音前已有输入草稿保留，用户确认时合并发送；取消、重录、离页、登录或会话变化均不得自动发送或回写旧结果。

错误：40000格式/大小/时长不合法，40001未识别到可用文字，40100未登录，42901本人识别仍在进行或服务繁忙，50000配置缺失/上游错误/超时。上游响应、凭据和音频不进入日志或对外错误。请求不可自动重试，无业务写入，不要求X-Idempotency-Key；同一用户仅允许一条在途识别，避免连点重复调用。

识别走服务端百炼Qwen3-ASR-Flash兼容接口，默认`ai.speech.model=qwen3-asr-flash`、baseUrl为百炼北京兼容端点；`AI_SPEECH_API_KEY`独立配置，缺省复用`ai.vision.api-key`（本地yaml或环境变量已配置的百炼密钥）。不把密钥放小程序，也不依赖OSS上传或微信第三方插件。语音服务缺配置只影响此接口，不阻止应用启动。前端须声明麦克风用途并处理拒绝授权、录音中断、无语音和识别失败。

## 设备添加准备（2026-10-15，尚未接入真实设备）

用户确认尚无具体设备型号。本次仅增加小程序页面、微信原生BLE发现、扫码/SN临时登记，不增加HTTP接口或后端DTO。登记数据仅保留在本次登录会话内存，统一标记“待适配”，不等于验证、绑定或连接成功；不写入glucose_record，不产生模拟血糖。

后续须确认厂商型号、二维码/SN规则、BLE服务/特征UUID、授权配对、读数解码与单位/时间约定，再由接口负责人确认绑定和读数入库契约。不得把任意附近蓝牙设备当成已支持血糖仪，不得用名称或SN猜测读数；二维码只提取SN文本，绝不自动请求或打开其链接。

## 高低血糖异常事件中心（2026-10-15）

### 给用户的回复

内部 `note` 仍只在管理端可见；新增 `userReply`（去空白后最多1000字），独立持久化到case与log（迁移 `V17__glucose_alert_user_reply.sql`），case另存 `repliedAt`。处理请求中省略/null保留回复，空字符串撤回，非空发布；历史内部备注不自动公开。

管理端列表/详情返回 `userReply/repliedAt`，日志返回当次操作后的 `userReply`。回复改变才更新 `repliedAt`（撤回时置空）；仅改内部备注不改变回复时间。幂等及版本校验包含回复。已处理/已关闭事件可在状态和内部备注不变时补改公开回复，不得重开，追加审计日志。

`GET /api/v1/glucose-alerts/replies?pageNum=1&pageSize=3`：C端登录，只查询当前用户的非空回复，按回复时间及case ID倒序，使用统一PageResult。调用方不得指定userId。白名单字段为 `{ id, recordId, recordDate, nodeCode, nodeName, glucoseValue, recordedAt, userReply, repliedAt }`，id为case ID；不返回内部备注、日志、操作人、手机号或他人数据。原记录/账号删除后不公开；原测量更正后，旧回复保留并明确关联旧快照，不附着到新测量。

用户端仅提供紧凑消息入口，由用户点击打开提醒/回复弹窗，支持刷新、分页和重试。退出页面、账号变化和晚到请求不得泄漏旧账号回复；原录入、拍照、曲线和统计不变，无用户写操作或强制弹窗。

### 异常事件查询及处理

- 规则版本 `glucose-alert-v1`：有效实测 `0.1–39.9 mmol/L`（最多 1 位小数）中 `<3.9` 为LOW，`>=10.0` 为HIGH，单位mmol/L。这是产品提醒阈值，不替代个人诊疗目标；缺失值和餐食预测不生成提醒，不改变原图表/达标率。
- 来源为未删除的 `glucose_record` 六个非餐点节点，排除删除账号。当前事件id为血糖记录ID字符串，默认PENDING；运营跟进保存到 `gp_glucose_alert_case`，追加审计到 `gp_glucose_alert_log`（迁移V16），不改历史血糖。
- `glucoseValue + recordedAt` 构成测量快照；重新测量或改值后新快照待处理，旧跟进不得覆盖新测量。原记录恢复正常或删除后退出当前异常列表，日志保留。

| 方法与路径 | 权限 | 说明 |
| --- | --- | --- |
| `GET /admin/v1/glucose-alerts` | `health:alert:view` | 参数 `startDate/endDate`（默认近30天，最多92天）、`keyword`（用户名/昵称，最多64字）、`alertType`（LOW/HIGH）、`status`、`pageNum/pageSize`；返回 `{ page, overview, lowThreshold, highThreshold }`，overview统计整个筛选范围而非当前页 |
| `GET /admin/v1/glucose-alerts/{id}` | `health:alert:view` | 返回 `{ event, history }`，包括当前真实血糖、原备注、脱敏手机号和全部快照处理日志 |
| `PUT /admin/v1/glucose-alerts/{id}/handling` | `health:alert:handle` | 请求 `{ glucoseValue, recordedAt, expectedVersion, status, note, userReply? }`；快照必填、版本从0开始、note去空白后1～1000字，返回当前事件 |

状态：`PENDING → PROCESSING/RESOLVED/CLOSED`，`PROCESSING → PROCESSING/RESOLVED/CLOSED`；终态不得重开。RESOLVED仅表示运营跟进完成，不表示血糖恢复。记录操作人、时间、状态、快照与requestId；行锁及expectedVersion防止覆盖。相同操作人重复提交相同状态/备注/回复幂等返回，不增日志；过期快照/版本冲突返回40900提示刷新。PUT按状态和版本保证幂等，不依赖随机客户端key。

查看权限继承已有健康档案查看角色，处理权限默认管理员；运维可另行分配。所有响应继续使用 `ApiResponse { code, message, data, requestId }`、成功码0、保留X-Request-Id，鉴权使用现有机制。不提供改删原血糖或用药剂量功能。

## 官方若依后端迁移约定（2026-10-09）

后端改为官方 RuoYi-Vue 多模块工程，由 `ruoyi-admin` 启动。所有原有路径、普通响应成功码 0、分页字段和 SSE 事件继续保持。管理端登录返回的 accessToken 改为若依 JWT，登录状态由 Redis 管理；旧后台会话在切换时失效，小程序 user_session 保留。运营身份与 sys_user 通过 gp_ops_identity_map 关联，既有 opsId 和审计字段语义保留。系统资源适配接口调用官方系统服务，业务分组参数独立保存于 gp_app_config。

管理端在线会话接口的 id 改为若依会话 UUID 字符串（客户端仅用于显示与强退路径）；其他字段继续保持。强退请求仍为 DELETE /admin/v1/ruoyi/online/{id}。账号禁用、密码和权限变更必须撤销或刷新受影响的 Redis 会话。新建运营账号写入若依账号并建立业务身份映射。

## 管理端 C 端用户管理

管理端“用户管理”页面必须读取业务库中的 C 端用户，不得回退到前端 Mock 数据，也不得与若依运营账号 `/admin/v1/ruoyi/users` 混用。

| 方法与路径 | 权限 | 数据来源 | 说明 |
| --- | --- | --- | --- |
| `GET /admin/v1/users?pageNum=1&pageSize=100&keyword=&accountStatus=&cancelState=` | `user:manage` | `user_account`，关联 `user_profile`、`user_health`、`glucose_record` | 分页查询 C 端用户；`accountStatus` 可传 `0`（禁用）、`1`（正常）、`2`（注销处理中）、`3`（已注销）、`4`（注销中·可恢复）；缺省时默认排除 `3`。`cancelState` 可传 `recoverable` / `expired`，把 `4` 拆成「还能救」与「已过期待清理」 |
| `GET /admin/v1/users/{id}/cancellation` | `user:manage` | `user_account_cancellation`、`user_cancel_logs` | 注销记录（只读）：`current` 当前活跃凭据、`history` 历史凭据、`logs` 审计事件，各取最近 20 条 |
| `POST /admin/v1/users/{id}/cancellation/recover` | `user:cancel:recover` | `user_account`、`user_account_cancellation`、`user_cancel_logs` | 取消注销（唯一可逆动作）；请求体 `{ "remark": "8–200 字" }`，备注必填，仅冷静期内可用，过期 409 |
| `PUT /admin/v1/users/{id}/status` | `user:manage` | `user_account.account_status` | 请求体为 `{ "accountStatus": 0 }` 或 `{ "accountStatus": 1 }`，用于禁用或解禁；注销中/已注销账号 409 |
| `GET /admin/v1/users/{id}/archive` | `health:archive:view` | `user_account` / `user_profile` / `user_health` / `glucose_record`（+ `meal_record` 汇总） | 健康档案详情，供管理端「健康档案」页替换 Mock 数据 |

列表返回统一的 `PageResult`，字段为 `pageNum`、`pageSize`、`total`、`pages`、`records`。每条用户记录同时返回账号表的 `username` 与资料表的 `nickname`；用户手机号仅返回脱敏值；血糖记录数与达标率取自未删除的 `glucose_record`，`mealCount` 取自未删除的 `meal_record`，不得用 Mock 数量冒充数据库数据。

档案详情 `GET /admin/v1/users/{id}/archive` 返回 `data`：`userId`、`owner`（`nickname` / `phoneMasked` 脱敏 / `age` / `gender` / `genderText` / `diabetesTypeText` / `registeredAt`）、`profile`（`birthDate` / `birthPrecision` / `bloodType` / `bloodTypeText` / `residence` / `occupation` / `height` / `weight` / `medication` / `exerciseHabit` / `diagnosedYm`）、`trend`（近 7 日 `{date, avg, okRate}`，仅含有记录的天）、`nodeStats`（各血糖节点 `{node, nodeName, avg, samples}`，节点名取自 `dict_glucose_node`）、`mealSummary`（近 30 日 `{recordDays, avgCarbsG, avgCal, topFoods}`）与 `summary`。
`owner.age` 按 `user_health.birth_date` 实时派生，无生日回退库中 `age`，两者皆无返回 `null`；`owner.gender`（0 未填写 / 1 男 / 2 女）取自 `user_profile.gender`，`genderText` 由服务端派生、与 C 端 `GENDER_TEXT` 同口径；`profile` 中新增的生日/血型/居住地/职业与 C 端 `GET /api/v1/users/me` 的 `health` 同口径，未填写返回 `null`，管理端只读展示为「未填写」。
**窗口口径已冻结：趋势 = 近 7 日、饮食汇总 = 近 30 日**（口径常量为 `AdminUserService` 内的 `TREND_DAYS` / `MEAL_SUMMARY_DAYS`）；变更需同步本契约与 `AdminUserServiceTest`。达标率口径为 `[3.9, 7.8)`，与用户列表 `complianceRate` 同源。
其中 `profile.height` / `profile.weight` 取自 `user_health`（`profile.health` 域，C 端 `PUT /users/me/health-profile` 写入，未填写返回 `null`），`summary`（AI 档案小结无数据源）**暂返回 `null`，为 TODO**，前端按空值展示；用户不存在时按公共 `40400` 处理。

以上接口全部返回公共 `ApiResponse { code, message, data, requestId }`。成功码为 `0`；非法状态使用公共 `40000`；用户不存在使用公共 `40400`；鉴权和系统异常继续由 `GlobalExceptionHandler` 按公共 `ErrorCode` 处理，禁止自定义另一套响应码。

## 管理端九时段记录可视化

管理端通过 `GET /admin/v1/health-records/nine-slot` 查看 C 端用户真实入库的九时段数据，权限复用 `health:archive:view`。查询参数为 `startDate`、`endDate`、`keyword`、`pageNum`、`pageSize`；日期为空时默认最近 30 天（含当天），单次查询最多 92 天，`keyword` 匹配用户名、昵称或手机号。

接口按“用户 + 业务日期”分页，返回 `overview` 与 `page`：

- `overview` 包含 `activeUsers`、`recordDays`、`glucoseRecords`、`mealRecords`、`totalRecords`、`avgGlucose`、`complianceRate`、`abnormalRecords`、`trend` 和 `nodeStats`；
- `page` 使用统一 `PageResult`，每条记录包含用户、日期、完成数、实测血糖均值以及 `slots`；`slots` 固定覆盖九个节点；
- 六个非餐点节点读取 `glucose_record`，返回实测 `glucoseValue`、来源、备注和记录时间；
- 早餐、中餐、晚餐读取 `meal_record`，返回食物摘要、碳水、预测值和记录时间；正餐预测值只能作为饮食记录详情展示，禁止计入 `avgGlucose`、达标率或真实血糖趋势；
- 达标口径与现有用户管理一致：实测血糖 `[3.9, 7.8)` 为达标，其他实测值计入异常记录。

接口只读，不提供后台修改或删除用户健康记录的能力。响应继续使用统一 `ApiResponse { code, message, data, requestId }`，成功码为 `0`。

## 管理端业务列表分页

模拟GI展示（2026-11-25）：用户要求的粗略数字仅供演示，单独保存在`food_gi_demo_estimate`。食品列表和详情新增可空字段`giDemoValue`，仅在真实`giValue`/`gi`为空时返回；两端必须标注“模拟GI，仅演示”，不能用其回填真实GI字段、食品编辑表单、饮食选择器或升糖负荷计算。已有GI、自动文献检索、历史记录及导出中的真实GI口径不变。

食品GI补全（2026-11-25）：既有食品接口字段不变，`giValue`/`gi`继续来自同一`food_nutrition.gi_value`。新增食品（含识别待审草稿）默认每分钟进入GI查找，每批最多3条；先按名称和分类查询`food_gi_reference`，未命中再检索悉尼大学公开数据库。模型仅用于名称翻译，不生成GI数值。无可靠匹配、同名试验冲突或无适用GI时保持NULL，不写0。当前常见做法的参考值在`food_gi_lookup`保留试验食物、来源、适用说明和状态，不表示当前食品实测；管理员可用已核对数值替换。联网不在食品保存事务内，失败次日重试，未知结果每7天复查。写入仅补空值且校验食品名称、分类和未删除状态，人工维护不会被迟到任务覆盖；GI、来源登记与食品缓存版本同事务提交，历史餐食快照不回填。

用户、食品和反馈三个管理列表统一使用服务端分页，响应 `data` 均为 `PageResult { pageNum, pageSize, total, pages, records }`。`pageNum` 从 1 开始，`pageSize` 范围为 1～100；筛选条件由服务端执行，管理端不得先拉取固定数量的数据再进行本地分页。

| 方法与路径 | 可选筛选参数 | 权限 | 说明 |
| --- | --- | --- | --- |
| `GET /admin/v1/users` | `keyword`、`accountStatus`、`cancelState`、`pageNum`、`pageSize` | `user:manage` | C 端用户分页；关键词匹配用户名、昵称或手机号；`cancelState=recoverable/expired` 拆分注销中；`accountStatus` 缺省排除已注销 |
| `GET /admin/v1/foods` | `keyword`、`categoryId`、`enabled`、`pageNum`、`pageSize` | `food:library:manage` | 食品分页；`enabled=true/false` 对应上架/下架 |
| `GET /admin/v1/feedbacks` | `keyword`、`feedbackType`、`replyStatus`、`pageNum`、`pageSize` | `feedback:manage` | 反馈分页；类型为 `1～4`，处理状态为 `0～3` |

运营端反馈列表按反馈 `id` 从小到大排序后执行分页，先提交的记录排在前面。页面只显示一列连续“序号”，计算方式为 `(pageNum - 1) * pageSize + 行索引 + 1`，翻页后继续编号；数据库 `id` 保留在接口中用于审批/回复，不另外显示为列表编号。

管理端食品营养库按表格实际可用高度及行高自动计算每页条数（范围1～100），不固定22条；窗口/容器尺寸变化后重算容量并回到第一页，相同容量不重复请求。分页栏保留在表格下方，支持切换页码或跳页。每次翻页均调用 `/admin/v1/foods` 获取服务端分页结果，禁止对旧数组响应进行本地切片以冒充服务端分页。关键词、分类与上下架筛选提交后回到第一页，后续翻页保留已提交的筛选条件；新增食品回到第一页，删除或下架导致当前页超出总页数时自动回到最后一个有效页。

反馈管理、用户管理和九时段用户每日明细使用同样的分页交互：默认 10 条、可选 10/20/50/100 条，表格内部滚动，分页栏展示总数、当前页和记录区间。页码与每页条数改变时重新请求各自服务端接口，筛选条件只在提交查询时生效并随翻页保留；反馈状态、用户状态变更或数据减少导致当前页越界时自动回退。九时段按“用户 + 日期”分页，`overview` 统计整个查询范围，不按当前页记录数计算，也不得随翻页丢失已提交的日期范围。

## 管理端内容媒体（资讯图 / 轮播图 / 资讯视频）

媒体素材页管理资讯配图、轮播图与资讯视频：走对象存储「凭证 → PUT → 登记」。开发可用 `STORAGE_PROVIDER=local` 或 `minio`；**部署默认 MinIO**（不默认阿里云 OSS）。稳定地址由服务端读私有对象，不把预签名 URL 写入 CMS 表。

| purpose | MIME | 大小上限 | biz_id | 稳定公开 URL |
| --- | --- | --- | --- | --- |
| `news` / `banner` | `image/jpeg`、`image/png` | 5MB | `CONTENT_NEWS` / `CONTENT_BANNER` | `/api/v1/cms/images/{id}` |
| `news-video` | `video/mp4` | 100MB | `CONTENT_NEWS_VIDEO` | `/api/v1/cms/videos/{id}` |

| 方法与路径 | 权限 | 说明 |
| --- | --- | --- |
| `GET /admin/v1/cms-media?purpose=` | `content:media:manage` | `purpose` 可选 `news` / `banner` / `news-video` / 省略（全部） |
| `POST /admin/v1/cms-media/upload-credentials` | `content:media:manage` | 请求 `{ purpose, bizType: 5, mimeType, sizeBytes }` |
| `POST /admin/v1/cms-media` | `content:media:manage` | 请求 `{ purpose, bizType: 5, storageKey, mimeType, sizeBytes }`；带 `X-Idempotency-Key` 时 24h 内同键重试直接回放首次登记结果 |
| `DELETE /admin/v1/cms-media/{id}` | `content:media:manage` | 软删除（`file_status=0`），仅本人运营账号上传的素材 |
| `GET /api/v1/cms/images/{id}` | 公开 | 返回已登记 CMS 图片二进制 |
| `GET /api/v1/cms/videos/{id}` | 公开 | 已登记 CMS 视频（MP4）；支持单段 `Range`，命中返回 `206` + `Content-Range`，内容流式输出 |

`media_file` 使用 `biz_type=CMS(5)`，`ops_id` 为当前运营，`user_id` 为空。Banner `image` / 资讯 `coverUrl` / `videoUrl` 填上述稳定相对路径。资讯 `videoUrl` 允许空值或 `http(s)` 外链；填 `/api/v1/cms/videos/{id}` 时，保存会校验该视频已登记且在架，否则 40000。资讯正文 `contentBody` 为 **HTML**（管理端富文本）；小程序详情用 `rich-text` 渲染，正文插图使用 `/api/v1/cms/images/{id}`。

## 管理端食物图片

2026-10-27食品换图优先级：管理员已上传并选用的稳定配图`/api/v1/foods/images/{mediaId}`保存到food_nutrition.image_url后，管理端列表、编辑重开和用户端foods列表/详情均优先使用该配图。未选择这类登记配图时仍优先识别来源实拍，旧内置卡通兜底不覆盖实拍；reviewImage/source_media_id保留供核对来源，不因换图清空或覆盖原文件。复用现有配图读取接口及字段，无新迁移；图片晚响应不能覆盖刚选择的新配图，启停和保存营养不改变当前配图选择。

2026-10-26 两端食品实拍同步：用户端 foods 列表/详情的 imageUrl 优先返回 `/api/v1/foods/{foodId}/image`，仅限未删除、AI_REVIEWED、已上架且关联 source_media_id 的食品。该公开二进制入口每次检查食品及分类仍启用，再读取与管理端相同的有效来源图，禁止通过任意媒体 ID 读取健康照片；未审核、下架、删除或禁用分类均返回404，成功 no-store/nosniff，桶仍私有。没有来源图时继续使用管理员保存的 image_url。小程序按当前 config.baseUrl 动态解析图片地址，进入/下拉同时刷新当前查询；空结果不补本地示例食品，失败明确提示，迟到请求/旧图片错误不得覆盖新图。

AI 识别食品优先使用用户上传的餐食实拍图作为管理端预览。识别服务只关联已验证归属的 MEAL 媒体，通过 `food_nutrition.source_media_id`（迁移 V30）保存首次来源；重复识别不覆盖已关联照片。管理端食品 DTO 的只读 `reviewImage` 对未删除、有来源且 `nutritionSource=AI_ESTIMATE/AI_REVIEWED` 的食品持续返回 `/admin/v1/foods/{id}/review-image`，不受启用/停用状态影响，旧的已审核食品同样适用。该字段不写入公开 `image`，不修改原照片或存储位置。

`GET /admin/v1/foods/{id}/review-image` 要求运营登录及 `food:library:manage` 权限，验证食品未删除、有 AI 识别来源，且来源媒体未删除/可用、为餐食图片后返回原图二进制，使用 `Cache-Control: no-store`；缺失或失效返回统一 404 响应。管理端携带 Bearer 读取为 Blob 预览，离页/换食品回收临时 URL；照片缺失或加载失败时回落已有配图，再回落内置图片。用户健康照片不经公开食品配图接口发布。编辑表单保留原始 `image`，显示用卡通兜底不自动保存成配图；启用/停用不改变来源关联。旧草稿无来源关联时继续显示原配图，下次同名高置信度识别时可补充来源。

新增与编辑食物可选择内置图片或已上传的食物图片，也可上传新的 JPG/PNG 图片（单张 1 字节至 5MB）。上传采用现有对象存储的“凭证 → PUT 文件字节 → 登记”流程，不将 base64 或浏览器临时地址写入食品表。

| 方法与路径 | 权限 | 说明 |
| --- | --- | --- |
| `GET /admin/v1/food-images` | `food:library:manage` | 查询已登记、可用的食物图片，返回 `{ id, fileUrl }[]` |
| `POST /admin/v1/food-images/upload-credentials` | `food:library:manage` | 请求 `{ bizType: 5, mimeType, sizeBytes }`；返回 `{ uploadUrl, storageKey, expireIn }` |
| `POST /admin/v1/food-images` | `food:library:manage` | 请求 `{ bizType: 5, storageKey, mimeType, sizeBytes }`；返回 `{ id, fileUrl }`；携带 `X-Idempotency-Key`，相同对象重复登记复用原记录 |

食物图片使用 `media_file` 的 `CMS(5)` 类型、`biz_id=FOOD_IMAGE` 和当前运营 `ops_id`，`user_id` 为空。服务端验证对象所属运营账号、文件大小、真实图片格式与尺寸，禁止登记其他用途图片。图片稳定地址为 `/api/v1/foods/images/{id}`；该地址公开读取经过登记的食物配图，成功返回图片二进制（与已有文件读取接口一致），失败返回统一 `ApiResponse`。私有对象存储通过服务端读取，不将短期签名下载地址保存到 `food_nutrition.image_url`。小程序从统一地址配置解析此相对路径。

管理端食品大类也可指定图片：`GET /admin/v1/food-categories` 返回 `{ id, name, sort, image }`；分类新增与编辑请求支持 `{ name, sort, image }`，`image` 为可选字段、最多 512 字符。图片地址持久化到 `food_category.image_url`（新增迁移 `V14__add_food_category_image.sql`）；旧分类没有图片时，由管理端根据分类名称展示内置图片。旧调用方省略 `image` 时保留原分类图片；传空字符串时清空自选图片并使用默认图。选择已有图片和上传新的 JPG/PNG 图片复用上述食物图片接口，分类列表与分类选择下拉框展示保存后的图片。

分类保存成功响应必须使用数据库回读结果；管理端保存后再次读取分类列表，确认目标分类的 `image` 与提交值一致才提示成功。后端仍返回旧结构、漏存图片或列表读取失败时，保留编辑弹窗与已上传图片并显示具体错误，禁止提示保存成功后悄悄退回默认图。

分类图片两端共用（2026-10-23）：`GET /api/v1/food-categories` 对已启用分类返回 `{ id, categoryName, sortNo, imageUrl }`，`imageUrl` 直接读取同一 `food_category.image_url`，与管理端 `image` 字段内容一致；未设置时返回空字符串。小程序优先使用该地址，上传图通过统一配置解析 `/api/v1/foods/images/{id}`，读取同一个已登记存储对象，不另行上传或复制。内置 `/images/foods/*.svg` 地址映射到小程序同款素材，空值/加载失败才显示按分类匹配的默认图；默认图与管理端一致。每次进入营养库或下拉刷新重新读取分类，晚返回的旧请求和旧图片错误回调不得覆盖新图；后台换图后用户再次进入或刷新即可同步，无需重新发布小程序。复用既有 V14 字段，无新增迁移。

九时段用户每日明细默认 10 条全部展开，分页栏置于这 10 条下方；每页选择更多条数时才限制表格高度并启用内部滚动。

## 免责声明版本门禁

用户登录或小程序从后台重新进入前台时，客户端读取 `/api/v1/users/me` 中的 `settings.disclaimerAgreed`、`settings.disclaimerVersion`，并与公开配置 `/api/v1/app-config?groups=TEXT` 返回的 `text.disclaimer.version` 比较。未同意，或已同意版本与当前版本不一致时，必须通过 `reLaunch` 进入免责声明页，阅读到底并成功提交同意前不得进入业务页面；已同意当前版本的用户正常进入首页，不重复打扰。

更新免责声明时，运维必须同时更新 `text.disclaimer` 与 `text.disclaimer.version`。用户通过 `POST /api/v1/users/me/settings/disclaimer-agreement` 提交当前版本，服务端再次校验版本并记录 `disclaimer_agreed`、`disclaimer_version`、`disclaimer_agreed_at`；版本不一致时拒绝提交并要求重新读取最新文案。

## 统一入口

| 调用方 | 路径前缀 | 责任边界 |
| --- | --- | --- |
| 用户端小程序 | `/api/v1/**` | 登录、内容、营养和设备血糖同步 |
| 管理后台 | `/admin/v1/**` | 运营账号、资讯、Banner 和营养库管理 |
| 运维探针 | `/actuator/health` | 存活检查，不提供业务数据 |
| 运营权限上下文 | `/admin/v1/system/user-info`、`/admin/v1/system/menus` | 当前账号的角色、权限标识与可见菜单 |
| 若依系统管理 | `/admin/v1/ruoyi/**` | 用户、角色、菜单、部门、岗位、字典、参数、公告、日志、在线会话、任务与代码生成 |

生产环境只有 Nginx 对外开放。Nginx 将前两类接口转发给后端容器，管理端静态资源也由同一个入口提供；调用方不得绕过网关访问 `8080`。

## 响应格式

所有业务接口均返回：

```json
{
  "code": 0,
  "message": "success",
  "data": {},
  "requestId": "d7b3..."
}
```

- `code = 0` 表示成功；非零值由前端作为业务失败处理。
- `requestId` 由网关或后端生成，并贯穿后端日志；反馈问题时必须携带它。
- `Authorization: Bearer <token>` 用于受保护接口。
- `X-Idempotency-Key` 用于可能被重试的写操作；同一业务动作不得生成多个不同 key。

## 管理端权限

管理端使用 RuoYi 的权限表达式约定：后端以 `@PreAuthorize("@ss.hasPermi('资源:动作:范围')")` 保护业务操作，权限数据来自 `sys_role`、`sys_ops_role`、`sys_permission` 和 `sys_role_permission`。登录响应以及 `/admin/v1/system/user-info` 均返回当前账号的 `roles`、`permissions` 与 `menus`；前端只能用它们控制可见性，不能替代后端鉴权。

## 完整若依模块

系统管理接口统一位于 `/admin/v1/ruoyi/**`，保持项目的版本前缀和 `ApiResponse` 响应格式，不能直接暴露官方项目的无版本路径。该区域包括：

| 资源 | 路径 | 权限标识 |
| --- | --- | --- |
| 运营用户 / 角色 / 菜单 | `/users`、`/roles`、`/menus` | `system:user:manage`、`system:role:manage`、`system:menu:manage` |
| 部门 / 岗位 | `/depts`、`/posts` | `system:dept:manage`、`system:post:manage` |
| 字典 / 参数 / 公告 | `/dict-types`、`/dict-data`、`/configs`、`/notices` | `system:dict:manage`、`system:config:manage`、`system:notice:manage` |
| 监控与审计 | `/online`、`/login-logs`、`/oper-logs`、`/monitor/server` | `monitor:online:list`、`monitor:logininfor:list`、`monitor:operlog:list`、`monitor:server:list` |
| 定时任务与生成器 | `/jobs`、`/generator/tables` | `monitor:job:manage`、`tool:gen:manage` |

所有写操作都必须携带现有的运营会话令牌；在生产调用时还应传入稳定的 `X-Idempotency-Key`。任务只接受平台内置、白名单化的任务键，禁止传入任意类名或脚本作为调度命令。

## 用户反馈闭环

### 用户移除导出任务与社区视频预览（2026-10-23）

`DELETE /api/v1/data-export-tasks/{id}` 要求C端登录，仅本人可幂等移除自己的任务；V40增加data_export_task.user_deleted_at，不更改全局is_deleted、不删除data_export_file或健康记录。用户列表/下载/生成均排除已移除任务；管理端查询/下载继续可用。重复移除成功，其他人的任务或不存在任务统一404；移除后相同clientRequestId不可复活原任务，需新请求标识，24小时限额仍计入被移除任务。管理端保留昵称，移除“社区号”展示，业务身份键继续用于鉴权及关联。

社区文章列表使用既有鉴权视频读取接口原地预览，点击才下载并播放，不冒泡进入文章；正文区域仍可进入详情播放。复用article-video组件的lazy模式，默认详情行为兼容；切换视频时暂停前一个，离页暂停播放，媒体/账号变化清理旧文件与迟到响应。

### 管理端全局待办提醒（2026-10-23）

2026-10-26新增食品审核：`GET /admin/v1/work-reminders`支持FOOD_REVIEW类型，标题“待审核食品”，按food_nutrition中is_deleted=0、nutrition_source=AI_ESTIMATE且shelf_status=0实时计数，latestAt为MAX(gmt_create)。接口准入增加food:library:manage，类别仍按各自服务端权限隔离。`GET /admin/v1/foods`增加可选pendingReview=true，仅返回相同待审核条件，分页/总数在SQL端筛选；false或不传不限制审核状态，与原categoryId/keyword/enabled条件取交集。消息点击跳转/nutrition/foods?review=pending&reminder=刷新标识，清空旧分类/关键词/页码，仅看待审核食品，同页再点也刷新。审核启用、保存或删除成功后立即刷新顶部汇总；原5秒前台轮询和无消息隐藏红点行为保留，无新增通知表或演示数据。

`GET /admin/v1/work-reminders` 返回 `{ total, items: [{ type, title, count, latestAt }] }`，不缓存，统一 ApiResponse。必须是已登录运营账号，且至少拥有 `content:news:list`、`feedback:manage` 或 `food:library:manage`；只查询和返回本人有权查看的类别。REPORT 为 state=OPEN 的真实举报、FEEDBACK 为官方回复为空且未删除的真实反馈（含历史未回复记录），FOOD_REVIEW为未删除且未上架的AI_ESTIMATE食品；已处理类别不计入。items只返回count>0类别，total是其数量之和，不返回原文、联系方式或模拟数据。直接查询既有业务表，无新通知副本或迁移。

管理端顶部主题左侧放置信封，total>0显示红点；点击弹层展示“新举报/新反馈”、真实数量和最新提交时间，点击对应项跳转其待处理列表并重置旧筛选及页码。同一页面再次点击也重新加载。红点表示未处理待办，打开弹层不改变业务状态；处理成功立即刷新，前台每5秒串行轮询，隐藏/离开/退出时暂停，切换账号丢弃旧结果。失败保留上次成功数据并提示重试，不伪装为无消息。

用户端与管理端共享 `feedback` 数据源，接口职责如下：

| 调用方 | 方法与路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| 用户端 | `POST /api/v1/feedbacks` | C 端登录 | 提交反馈，初始状态为 `0`（已收到） |
| 用户端 | `GET /api/v1/feedbacks` | C 端登录 | 只查询当前用户反馈及官方回复 |
| 管理端 | `GET /admin/v1/feedbacks` | `feedback:manage` | 分页查询全部用户反馈 |
| 管理端 | `PUT /admin/v1/feedbacks/{id}/reply` | `feedback:reply` | 更新处理状态与官方回复 |

处理状态统一为两个：`0` 待审批、`2` 已完成。以是否存在非空官方回复为准，历史1/3状态也按此规则读取；列表replyStatus筛选仅接受0/2，分页数量与筛选一致，全局FEEDBACK待办仅统计未回复且未删除的记录。PUT回复必须填写1～1000字的非空officialReply，成功后服务端自动保存reply_status=2、回复人与时间；不提供手选处理中、关闭或清空回复的操作。旧调用方可继续传replyStatus(0～3)，仅作兼容校验，不覆盖自动完成规则；管理端提交固定携带replyStatus=2与officialReply，以兼容仍要求replyStatus非空的旧后端，新后端也支持省略此字段。重复提交同样回复保留同一记录；用户端仍通过本人反馈查询读取回复。无新增表或数据迁移，历史官方回复和审计记录保留。

## 设备数据同步

用户端通过 `POST /api/v1/device/glucose-sync` 将血糖记录提交到同步服务。请求必须使用已登录用户的令牌，记录应带来源侧稳定的 `externalRecordId` 以便追踪重试来源；当前服务按用户、业务日期和血糖节点执行写入或更新，重复同步同一节点不会新增记录。接口修改前必须同步更新用户端调用、服务端 DTO 和测试。

## 九时段统计

2026-10-14 记录页今日曲线交互：固定保留九时段横轴位置，仅非餐点的有效实测血糖参与折线和Y轴范围。点击实心点高亮该点，并在曲线下方展示时段、血糖、真实记录时间、来源和备注；点击空心占位点只提示无实测数据，空白处取消选择，不修改记录、不受录入截止限制。使用Canvas本地坐标进行扩大命中判断，滚动/多指操作不当作点击；不使用遮盖Canvas的弹窗。

沿用 `GET /api/v1/day-boards/{recordDate}` 与 `GET /api/v1/meal-records` 同步当日看板，同时调用既有 `GET /api/v1/glucose-records?startDate=yyyy-MM-dd&endDate=yyyy-MM-dd&pageSize=100` 获取真实 `recordedAt/sourceType/remark`。血糖记录列表成功时优先使用其完整快照；列表失败时可使用看板值，但只在缓存血糖值一致时保留旧记录时间，否则显示“时间未提供”，不得用当前时刻补齐。旧同步/绘制回调在离开页面或切换日期后须失效；无服务端DTO变更。

2026-10-14 日历视图层级调整：`month` 模式显示所选年份的1～12月入口，点击月份切换至 `day` 模式。`day` 模式展示该月完整日期日历，原完成度着色及选中日期高亮保留；日历下方同时显示选中日期的九时段明细、完成率及实测均糖，不再以日明细替换日期日历。支持切换年份、月份、相邻日期及返回月份列表。月份入口只表示导航，不伪造全年统计、不额外添加年度接口；日期日历沿用统计接口，日明细并行调用血糖记录与饮食记录接口，加载/错误状态独立，快速切换时不得显示旧日期数据。选择月份或日期仍清除手动选周覆盖，血糖周视图默认跟随该日期。

用户端时段选择与拍照、确认保存共用截止规则（设备当地时间）：10:00 截止早餐前与早餐；14:00 截止早餐后、午餐前与午餐；20:00 截止午餐后、晚餐前与晚餐；晚餐后不设日内截止。截止时间点本身视为已截止，页面回到前台、点击节点和确认保存时均再次校验。该规则限制当天录入入口，不影响已保存记录的查询与后台展示。

用户端通过 `GET /api/v1/glucose-records/summary` 获取统计页数据。每天的完成度按九时段计算：六个非餐点节点读取 `glucose_record`，早餐、中餐、晚餐三个餐点节点读取 `meal_record`；同一日期同一节点最多计一次，因此单日完成数范围为 `0-9`。正餐是否由拍照识别生成不影响统计，只要该餐点已有有效饮食记录即视为完成。

统计页周曲线必须传入当前选中日期所在自然周的 `startDate` 与 `endDate`（周一至周日），不能只传 `year/month` 后始终展示服务器当前周。曲线按每日实测血糖均值绘制；正餐记录不作为血糖值，无记录日期保留横轴占位，已有数值点按日期顺序连接。

2026-10-14 血糖视图支持独立选周：默认跟随日历/月视图选中日期；点击曲线卡片中的周日期范围弹出选周面板，按月份列出与该月相交的完整自然周（允许跨月、跨年），可切换月份并选择。手动选周仅替换请求中的 `startDate/endDate`，`year/month` 仍对应原日历月份，不改变日历选中日期；月度指标与时段分布仍使用原日历月份。后续改变日历日期/月份或点击“跟随日历”时，清除手动周覆盖。周曲线和周摘要同步更新；快速切周时旧请求不得覆盖新选择，失败须显示重试状态而非把旧数据当成新周结果。沿用现有接口，无后端 DTO 变更。

响应中的 `calendar.days[].recordCount`、`monthStats.totalRecords`、`monthStats.recordDays`、`checkIn.todayCount`、`checkIn.streakDays` 和 `checkIn.monthRecordDays` 均按血糖与正餐记录合并后的九时段口径计算；`checkIn.totalNodes` 固定来自启用的九时段字典。`monthStats.avgValue/maxValue/minValue`、`week`、`slotStats` 和 `trend` 只统计具有真实数值的血糖记录，禁止把餐食预测值当成实测血糖。

`monthStats.complianceRate` 当前表示当月有任一时段记录的天数除以当月总天数，客户端必须展示为“记录率”或“打卡率”，不得展示为血糖达标率。

## 饮食记录

### 正餐照片识别与营养库匹配

确认照片后上传为 `MEAL(3)`，调用 `POST /api/v1/meal-analysis`，请求 `{ mediaId, nodeCode, foodText? }`。需要用户登录，校验照片归属和餐点节点，补充文字最多200字；携带稳定 `X-Idempotency-Key`，客户端超时90秒。取消/离开页面不写入饮食记录。

餐食场景复用视觉通道凭据（`ai.vision.*`），模型由场景解析给出（`ai_scene_config.model_code` → 视觉默认），不再有独立的 `ai.meal.model`；响应里的 `model` 与真正调用的模型同源，不改变血糖 OCR 模型。响应含 `model`、`items`、`carbsG`、`caloriesKcal`、`matchedCount`、`newFoodsCount`、`warnings`。明细含食物名、`foodId`（仅上架食品）、`libraryFoodId`、分类码、估算重量、每100g营养、按份量计算的营养、GI（库中已有时）、`nutritionSource`、`libraryStatus`、置信度。无法确定的数值返回空，客户端要求补充或重新识别，不得替换为示例值。

规范化食品名后精确匹配 `food_nutrition`，已有食品必须使用库中营养，严禁模型覆盖。可信的新食品自动入库为待审核条目（`shelf_status=0`、`nutrition_source=AI_ESTIMATE`），保留来源模型；使用现有唯一键防止重复登记。模型估算明确标记，运营核对营养后可编辑上架。待审核 ID 不作为上架 `foodId` 提交，饮食记录保存食物名和营养快照。迁移 `V15__add_food_nutrition_source.sql` 保存来源。

确认食物及份量后使用原饮食记录接口保存照片与明细。餐后血糖预测已于阶段 4 下线（`POST /api/v1/predictions/meal-glucose` 返回 410），页面改用整餐升糖负担分析（`POST /api/v1/meal-suitability/preview`），未提供实测血糖仍可保存饮食。

【历史存档，已下线】2026-10-14 临时演示的“模拟预测评分”与 `frontend/services/meal-score-preview.js` 均已在餐食模块改版中删除；模拟评分不写入数据库、不参与统计。

用户端确认餐食后写入饮食记录与营养快照；快照在保存时点固化、不可变，不提供字段级修改（改 = 重新保存覆盖），不随营养库实时联动。同日同餐点重复保存为覆盖写入，不新增记录。

| 方法与路径 | 权限 | 说明 |
| --- | --- | --- |
| `POST /api/v1/meal-records` | C 端登录 | 保存（覆盖写入）饮食记录；`nodeCode` 须为餐点节点（`breakfast`/`lunch`/`dinner`） |
| `GET /api/v1/meal-records?recordDate=yyyy-MM-dd` | C 端登录 | 按日查询当前用户的饮食记录（含明细与照片 URL） |
| `DELETE /api/v1/meal-records/{id}` | C 端登录 | 逻辑删除饮食记录（含明细），仅限当前用户 |

保存请求体字段：`recordDate`（必填）、`nodeCode`（必填，餐点）、`mediaId`（餐食照片 ID，可空，须为当前用户 `MEAL` 类型）、`foodsText`（可空，≤512，为空时按明细食物名拼接兜底）、`carbsG`（可空，≥0，为空时按明细求和兜底）、`hungerLevel`（可空，`1` 饱腹 / `2` 一般 / `3` 微饿）、`supplementText`（可空，≤512）、`predictNow` / `predictSuggest`（可空，`(0,40)`）、`suggestText`（可空，≤512）、`algorithmVersion`（可空，≤8，算法版本号如 `v2.1`）、`recommendationStatus`（可空，≤16，`IN_RANGE|ABOVE|BELOW|LOW|DANGER|INFEASIBLE`）、`items`（可空，≤50，每项含 `foodId` 可空、`foodName` 必填 ≤64、`weightG` / `carbsG` / `caloriesKcal` 可空 ≥0，`foodId` 非空时须为上架食物）。

【阶段 4 起停止写入】预测三列 `predictNow` / `predictSuggest` / `suggestText` 由 prediction 客户端串联在用户确认后携带，服务端只校验范围与长度、不重算；两个模块未上线期间传空即可。`algorithmVersion` / `recommendationStatus` 由 prediction 客户端随预测结果一并携带并落库（`meal_record` 增列 `algorithm_version` / `recommendation_status`，均可空），供后续统计按算法版本 / 推荐状态过滤，`DANGER` / `INFEASIBLE` 状态同样落库。删除后同日同餐点可重新保存。

## 餐后血糖预测

> **已下线（阶段 4）**：本接口现在固定返回 HTTP 410 / `code=41000`。以下为历史契约存档，仅用于旧版本排障；过渡期结束后删除路由与 `prediction/**`。

用户端通过 `POST /api/v1/predictions/meal-glucose` 获取餐后 2 小时血糖预测。服务端为纯计算：不落库、不查 `glucose_record` / `meal_record`，自身无持久化，可重复调用（重算 = 同接口携带补充信息重复调用）；唯一服务端读取是健康档案的分类参数（经 `profile.health` 服务接口自取，未建档时兜底建档 + 默认参数分档，正常返回）。食物数据由客户端从 ai 分析结果转发（ai 未上线时前端可手输联调），当前血糖由客户端传入，服务端不查血糖记录、不设默认值。

| 方法与路径 | 权限 | 说明 |
| --- | --- | --- |
| `POST /api/v1/predictions/meal-glucose` | C 端登录 | 餐后 2h 血糖两段式预测（现状 / 建议文案 / 按建议量再预测），`nodeCode` 须为餐点节点（`breakfast` / `lunch` / `dinner`） |

请求体字段：`nodeCode`（必填，餐点）、`currentGlucose`（必填，`(0,40)` mmol/L）、`carbsG`（必填，≥0）、`items`（可空，≤50，每项 `foodName` 必填 ≤64、`categoryCode` 必填 `1-9` 且**透传不落库**——前端从 food 库选食时详情自然带 `category_code` 填入、`weightG` / `carbsG` 可空 ≥0）、`portionRatio`（可空，`(0,2]`，默认 1.0）、`medicationTaken`（可空布尔，默认未服药；v2 起不改变预测结果，仅采集留档用于后续校准）、`exerciseDone`（可空布尔，默认未运动）、补充原文（可空，≤200）。

响应 `data`：`predictNow`（现状预测）、`suggestText`（建议文案——`items` 非空走分食物建议，为空退回碳水换算，均不调 LLM）、`predictSuggest`（按建议量再预测）、`suggestCarbs`（推荐总碳水 g，1 位小数；危险高血糖场景为 0）、`suggestItems`（分食物结构化建议，与 `suggestText` 同源派生；每项 `foodName` + `suggestWeight`：数值=建议吃 Xg、`0`=不建议、`null`=保持原份量（正常）；整体降级/暂缓进食/无明细场景为空数组）、`algorithmVersion`（`"v2"`——2026-11 起：引入回归均值收缩项 `shrinkK=0.441`，响应系数按 ShanghaiT2DM 真实队列校准，历史 v1 口径见 git；算法数值/系数/文案变更时升级）。预测数值均收口到 `[0.1, 39.9]` 并保留 1 位小数。

| 场景 | code |
| --- | --- |
| `nodeCode` 缺失/空白、`currentGlucose` 缺失或 ∉ `(0,40)`、`carbsG` 缺失或为负、补充标签非法值、`items` 要素非法（`foodName` 缺失、`categoryCode` 缺失或 ∉ `1-9`、数值越界） | `40000` BAD_REQUEST |
| `nodeCode` ∉ 餐点节点 | `40001` BIZ_REJECTED |
| 未建档（首次调用触发兜底建档 + 默认参数，正常预测） | `0` |
| 未登录 / 令牌失效 | `40100` UNAUTHORIZED |
| 系统异常 | `50000` INTERNAL_ERROR |

出参示例（入参 `{ "nodeCode": "lunch", "currentGlucose": 6.0, "carbsG": 60 }`，无 `items` 走碳水换算兜底文案；未建档用户按默认档案分档）：

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "predictNow": 8.0,
    "suggestText": "建议本餐摄入碳水约 52 g（约米饭 199 g）",
    "predictSuggest": 7.8,
    "suggestCarbs": 51.9,
    "suggestItems": [],
    "algorithmVersion": "v2"
  },
  "requestId": "d7b3..."
}
```

## 对话与图片消息

用户端对话页（`frontend/pages/voice/voice`）的文本与图片消息走同一组接口：**图片不单独开接口**，只换 `msgType` 与媒体引用字段。

| 方法与路径 | 权限 | 说明 |
| --- | --- | --- |
| `POST /api/v1/chat-sessions/current` | C 端登录 | 获取或创建当前会话（2.23） |
| `GET /api/v1/chat-sessions/{sessionId}/messages` | C 端登录 | 按游标读取当前用户的历史消息 |
| `POST /api/v1/chat-sessions/{sessionId}/messages` | C 端登录 | 写入用户消息（2.24）；`clientMsgId` 必填且幂等 |
| `POST /api/v1/chat-sessions/{sessionId}/completions` | C 端登录 | SSE 流式补全（2.25） |

`msgType` 语义：`1` 文本 / `2` 图片 / `3` 语音。

历史查询参数：`pageSize` 默认 20，范围 1–100；`beforeSeq` 可选正整数，表示仅取该序号之前的消息。首次不传游标，读取最新一页。返回 `data={records,hasMore,nextBeforeSeq}`，每页 `records` 按 `seqNo` 升序，向前翻页使用 `nextBeforeSeq`，以 `hasMore` 判断是否需要继续。仅返回当前用户拥有的会话中未删除的用户、助手消息，不返回系统提示词；会话不存在或不属于当前用户统一返回 404。记录字段包括 `id,seqNo,msgRole,msgType,contentText,mediaId,voiceMediaId,mediaUrl,modelCode,createdAt,finishReason`，Long ID 仍为字符串。`mediaUrl` 仅对仍可用且归属匹配的图片返回，媒体不可用时为 null，文本历史仍保留。重新进入当前会话时先恢复历史，再在末尾显示本次完整欢迎卡片；欢迎卡片仅用于展示，不写库、不触发模型调用。已结束或归档会话只读，历史可继续分页。

会话列表使用 `GET /api/v1/chat-sessions`，删除使用 `DELETE /api/v1/chat-sessions/{sessionId}`，置顶使用 `PATCH /api/v1/chat-sessions/{sessionId}/pinned`（`isPinned`），新对话复用 `/current` 并传 `forceNew=true`。这些接口与 V21 会话生命周期更新保持一致。

- `msgType=1`：必填 `contentText`；
- `msgType=2`：必填 `mediaId`；`contentText` 可同时携带用户随图片一起发的文字，也允许为空（纯图片）；
- `msgType=3`：必填 `voiceMediaId`（ASR 未接入，服务端暂不生成回复）。

**媒体引用必须属于当前用户。** 服务端对 `mediaId` / `voiceMediaId` 执行「主键 + `userId` + 业务类型 + 可用状态」的归属校验，业务类型分别为 `CHAT_IMAGE(4)`、`CHAT_VOICE(6)`；2.25 在读图之前会再校验一次。不属于当前用户的引用一律拒绝，且错误文案**不区分「不存在」与「不是你的」**，避免泄露他人 `mediaId` 是否存在。

**图片消息的上传顺序（三步不可颠倒）：**

1. `POST /api/v1/media-files/upload-credentials`（`bizType=4`）→ 得到 `storageKey` 与预签名 PUT URL；
2. 客户端直接把文件字节 PUT 到该 URL（有效期 300 秒，不经过后端）；
3. `POST /api/v1/media-files` 登记 → 得到 `mediaId`，此后才能用于 2.24。

开发环境默认使用后端自带的本地文件存储，不要求开发者另外安装 MinIO。此时第 1 步返回的是同一后端生成的一次性 PUT URL（`/api/v1/media-files/local-uploads/{token}`），该 URL 与本地文件读取地址仅在 `storage.provider=local` 时开放；向该本地上传地址 PUT 文件字节时必须携带 `Content-Type: application/octet-stream`，禁止使用 `application/json`，否则 JSON 请求过滤器会破坏二进制内容。`storage.provider=minio` 时开发态同样签发同源代理 PUT（`/api/v1/media-files/minio-uploads/{token}`），由后端写入 MinIO，避免浏览器依赖桶 CORS。部署默认 MinIO；若显式 `STORAGE_PROVIDER=aliyun-oss` 则使用私有 OSS 预签名 URL，并遵循凭证签名约束。除这一传输头差异外，调用方始终按上述三步协议处理。课程部署可显式关闭对象存储，按下方 disabled 契约拒绝上传。

**2.25 的 SSE 事件契约不变**：仍是 `delta` / `done` / `error`，`done` 必带完整正文。图片轮次对客户端**完全透明**——服务端内部先调用视觉模型产出客观描述，再把描述交给文本模型组织回答，2.25 的入参出参与文本轮次一模一样，前端不需要区分也不需要新增事件。

客户端注意两点：

- 图片轮次首字延迟明显高于文本轮次（要先完成一次视觉识别），沿用现有「正在思考…」占位即可，**不要用固定超时判定失败**；
- 服务端会把图片的描述写入该条消息，供后续轮次回看（例如发完图再问「那我晚饭吃多少」），因此多轮追问图片内容是支持的。


## 部署时关闭文本 AI

服务器设置 `SPRING_AI_MODEL_CHAT=none`、`AI_VISION_ENABLED=false` 时，不初始化模型客户端，不需要模型 Key。
非 AI 接口继续工作；实际请求文本 AI 时返回现有 ApiResponse 业务拒绝错误（BIZ_REJECTED），提示“文本 AI 未启用”。
接口路径、成功响应和 SSE 协议保持现有契约。

> 2026-11 协议统一后 `spring.ai.model.chat` 不再用于「选择哪个 provider」，只剩 `none` 这个关闭语义；
> 启用时删掉该变量（或设为任意非 `none` 值），并提供 `AI_DEEPSEEK_API_KEY`（或 `application-local.yaml` 里的 `deepseek.apiKey`）。
> 文本通道其余参数走 `AI_TEXT_BASE_URL` / `AI_TEXT_MODEL` / `AI_TEXT_TEMPERATURE` / `AI_TEXT_MAX_TOKENS`。


## 课程部署：关闭对象存储

设置服务器环境变量 `STORAGE_PROVIDER=disabled` 时，不创建 OSS 或 MinIO 客户端，不需要云存储凭据。
媒体上传凭证、对象校验和读取等存储操作返回现有 ApiResponse 的 BIZ_REJECTED，提示“文件存储未启用，当前环境不支持文件上传与读取”。
不生成虚假上传 URL、不登记不存在的媒体、不返回模拟上传成功。
已有接口路径、DTO、响应封装保持不变；其他模块仍可使用数据库和 Redis。
此模式不覆盖上传功能验收，头像上传、饮食图片上传、图片聊天等依赖对象存储的操作不可用。
## 血糖仪 OCR 识别

血糖仪图片先按媒体三步流程上传并登记为 `GLUCOSE(2)`，随后创建 OCR 任务。OCR 只识别图片中的血糖数值和单位；餐前/餐后节点由用户进入拍照页前选择，服务端不得根据图片猜测 `nodeCode`。识别结果只用于预填，必须由用户确认或修改后再调用血糖记录接口入库。

| 方法与路径 | 权限 | 说明 |
| --- | --- | --- |
| `POST /api/v1/ocr-tasks` | C 端登录 | 创建异步识别任务；请求体 `{ "mediaId": 1001, "bizType": 1 }`，须携带稳定的 `X-Idempotency-Key` |
| `GET /api/v1/ocr-tasks/{id}` | C 端登录 | 查询当前用户的任务状态与识别结果 |

任务状态统一为：`0` 待处理、`1` 处理中、`2` 成功、`3` 失败。`bizType=1` 表示血糖识别；本期不开放 `bizType=2` 餐食 OCR。媒体必须属于当前用户、状态可用且业务类型为 `GLUCOSE(2)`。

成功结果中的 `ocrResult` 固定为：`schemaVersion=1`、`bizType=1`、`suggestedValue`（`mmol/L`，无法可靠识别时为 `null`）、`confidence`（`0-100`）和 `rawText`。即使状态成功，`suggestedValue=null` 也表示图片质量不足，客户端必须进入手工输入。任务失败时返回 `errorMsg`，客户端仍应允许用户手工记录。

用户确认后调用 `PUT /api/v1/glucose-records/by-node`：采纳 OCR 值时必须传 `sourceType=2` 和原 `mediaId`；用户改为手工输入时传 `sourceType=1`，但仍可携带原 `mediaId` 供追溯。非空 `mediaId` 必须属于当前用户、状态可用且类型为 `GLUCOSE(2)`。血糖值继续执行服务端校验：`mmol/L`，范围 `0.1–39.9`（`DECIMAL(4,1)`，最多 1 位小数）；多余小数位或越界返回 `40000`，不得依赖数据库舍入。识别接口不得直接写入 `glucose_record`。

## 邮箱登录（合入）

| 方法与路径 | 权限 | 说明 |
| --- | --- | --- |
| POST /api/v1/auth/email/codes | 匿名 | 向邮箱发送 6 位验证码；scene 为 login 或 ind；同邮箱 60 秒冷却 |
| POST /api/v1/auth/email/sessions | 匿名 | 邮箱验证码登录 |
| PATCH /api/v1/users/me/email | C 端登录 | 绑定/换绑邮箱 |

## 设备数据同步

用户端通过 POST /api/v1/device/glucose-sync 提交厂商原始报文。请求体为 { provider, deviceSn?, payload }：provider 路由到对应适配器（MOCK / HUAWEI / HEALTH_CONNECT / APPLE_HEALTH / NIGHTSCOUT），适配器将 payload 转为统一血糖样本后按用户、业务日期和血糖节点幂等写入。MOCK 的 payload 为 { readings:[{ recordDate, nodeCode, value, unit, externalRecordId }] }。传入 deviceSn 时须已绑定当前用户且启用，成功后刷新 last_sync_at，并写入 device_sync_log 一条流水（sample_count / created_count）。

## 用户端设备管理

唯一认设备靠 deviceSn；选适配器用 provider 字符串（MOCK / HUAWEI / HEALTH_CONNECT / APPLE_HEALTH / NIGHTSCOUT）。会话内「待适配」草稿不写库，确认绑定后才进入下列接口。

| 方法与路径 | 权限 | 说明 |
| --- | --- | --- |
| GET /api/v1/devices | C 端登录 | 当前用户已绑定设备列表（含禁用项，前端按 status 展示） |
| POST /api/v1/devices/bind | C 端登录 | 自助绑定：SN 空闲则新建并归属当前用户；已有空闲档案可认领；已被他人占用则冲突。建议写操作带 X-Idempotency-Key |
| POST /api/v1/devices/{id}/unbind | C 端登录 | 解绑：可选 body `{ deleteHistory? }`；清空 user_id，保留档案；撤销云授权；`deleteHistory=true` 时先软删该设备体征/同步史及可归因设备源九时段血糖；仅本人可操作 |
| POST /api/v1/devices/{id}/history/clear | C 端登录 | 清除该设备可归因历史（体征、同步样本/流水、可归因设备源九时段血糖），不解绑；仅本人当前绑定设备 |
| GET /api/v1/devices/{id}/sync-logs?limit=10 | C 端登录 | 本人设备近 N 次同步流水（默认 10，最大 50）；按时间倒序；他人设备 id 业务拒绝 |
| GET /api/v1/devices/{id}/sync-logs/{logId}/samples | C 端登录 | 本人某次同步的血糖样本快照（只读）；校验设备与流水归属本人；返回 { syncedAt, sampleCount, points:[{ recordedAt, nodeCode, glucoseValue }] } 按 recordedAt 升序；旧流水无快照时 points 为空数组 |

绑定请求体：`{ deviceSn, provider, deviceName?, deviceCategory?, deviceModel? }`。列表项：`{ id, deviceSn, deviceName, provider, deviceCategory?, deviceModel?, deviceStatus, lastSyncAt, bound, cloudLinked }`（bound 恒为 true；deviceCategory 闭集 CGM/BGM/PUMP/PEN/BAND/WATCH/RING/HUB/SCALE/BP/OXIMETER/OTHER 可空；deviceModel 可空；cloudLinked 表示已关联有效厂商云授权，首期仅 HUAWEI；响应不含 token）。同步流水项：`{ id, provider, sampleCount, createdCount, remark, syncedAt }`。

## 华为健康云授权与拉取（首期）

服务端持有华为 OAuth 应用凭证与用户 token（表 device_cloud_credential，token 应用层加密）。小程序不持有厂商密钥。HUAWEI_CLOUD_ENABLED 未开启或未配置凭证时，下列接口业务拒绝，不影响 POST /api/v1/device/glucose-sync 演示推送。

| 方法与路径 | 权限 | 说明 |
| --- | --- | --- |
| GET /api/v1/devices/cloud/huawei/authorize-url | C 端登录 | 可选 deviceId；返回 { authorizeUrl, state } |
| GET /api/v1/devices/cloud/huawei/callback | 匿名（华为回调） | code + state；换 token 后 302 回跳小程序 |
| GET /api/v1/devices/{id}/cloud-auth | C 端登录 | { linked, expiresAt, scopes? } |
| DELETE /api/v1/devices/{id}/cloud-auth | C 端登录 | 撤销云授权 |
| POST /api/v1/devices/cloud-pull | C 端登录 | { deviceId? }；服务端拉血糖 samplePoints 后复用适配器入库，并追加多体征拉取入库；同用户+设备最短间隔 60s |

cloud-pull 成功：{ provider, items, devices?, vitalSampleCount, vitalCreatedCount }（items 同 SyncResponse；devices 为按设备汇总可选列表；vital* 为体征样本计数，无则为 0）。

| GET /admin/v1/devices/{id}/sync-logs/{logId}/vital-samples | device:manage | 某次同步的体征样本快照（只读）；旧流水无快照时 points 为空数组 |

## 管理端设备档案

| 方法与路径 | 权限 | 说明 |
| --- | --- | --- |
| GET /admin/v1/devices | device:manage | 分页；可选 keyword、deviceStatus、provider、deviceCategory、bound、cloudLinked；列表项含 deviceCategory、deviceModel、cloudLinked、syncHealth（OK/NEVER/STALE，48h）、createdAt |
| POST /admin/v1/devices | device:manage | 创建；可选 deviceCategory、deviceModel；未传类型时可按 SN/名称启发式回填 |
| PUT /admin/v1/devices/{id} | device:manage | 更新名称/厂商/类型/型号/绑定用户；类型为空时可启发式回填 |
| PUT /admin/v1/devices/{id}/status | device:manage | 启用/禁用 |
| DELETE /admin/v1/devices/{id} | device:manage | 逻辑删除 |
| GET /admin/v1/devices/{id}/sync-logs?limit=20 | device:manage | 近 N 次同步流水（默认 20，最大 50） |
| GET /admin/v1/devices/{id}/sync-logs/{logId}/samples | device:manage | 某次同步的血糖样本快照（只读）；校验 log 属于该设备；返回 { syncedAt, sampleCount, points:[{ recordedAt, nodeCode, glucoseValue }] } 按 recordedAt 升序；旧流水无快照时 points 为空数组 |
| GET /admin/v1/devices/{id}/cloud-auth | device:manage | { linked, expiresAt, scopes?, vendorSubjectMasked? }；无 token |
| DELETE /admin/v1/devices/{id}/cloud-auth | device:manage | 撤销云授权 |

设备成功同步且绑定了档案时，除写入 device_sync_log 外，还将本次统一血糖样本快照到 device_sync_sample（与流水同事务），供管理端与小程序只读曲线；历史流水不回填。

## 服务器资源监控（2026-10-22）

新增只读接口 `GET /admin/v1/ruoyi/monitor/resources`，沿用 `monitor:server:list` 权限，返回 ApiResponse，成功码0并保留X-Request-Id。现有 `/monitor/server` 的 JVM 统计语义不变。

资源来自宿主机 systemd 采集器，每10秒采集 `/proc/stat`、`/proc/meminfo`、`/proc/uptime`、根文件系统容量，以及仅本项目 Compose 容器的 Docker 状态和资源。Web容器只读挂载快照目录，不挂载Docker socket，不接受命令/路径参数，不返回进程参数、环境变量、密钥、IP或主机名。

`data = {available, stale, message, snapshot}`。文件不存在/损坏时 available=false、snapshot=null；采样超过30秒或时间异常时 stale=true，必须显示原采样时间与过期警告，不伪装为实时。数据缺失用null，不补0。容器采集失败时 containersAvailable=false、containers=[]，独立提示，不影响真实宿主机指标展示。

snapshot格式：schemaVersion=1；sampledAt为UTC ISO时间；host={cpuPercent(首样本可null),cpuCores,memoryTotalBytes,memoryAvailableBytes,memoryUsedBytes,memoryPercent,swapTotalBytes,swapUsedBytes,diskTotalBytes,diskUsedBytes,diskFreeBytes,diskPercent,uptimeSeconds}；containersAvailable:boolean；containers=[{name,service,state,cpuPercent,memoryUsedBytes,memoryLimitBytes(无限制时null)}]；history=[{sampledAt,cpuPercent,memoryPercent}]，最多60个按采样时间递增的样本；containers最多30行。所有容量单位bytes、利用率百分比0~100（容器CPU可超过100%）。内存used=total-available，包含可回收缓存的口径与完全空闲内存区分；磁盘为根文件系统used/total，不聚合容器overlay。

管理端每10秒串行刷新，切后台暂停、恢复可见时刷新、离开页面清理定时器并丢弃迟到响应。图表使用服务器快照历史，刷新页面不伪造历史。非生产环境未安装采集器时明确显示“尚未采集”，不使用Mock数据。当前值、趋势、容器资源与JVM统计分别标明范围。部署须安装采集器并将公共快照目录只读挂载至 `/app/monitor`；后端默认读取该目录下metrics.json，可通过SERVER_METRICS_PATH配置，不添加数据库迁移。
# 2026-10-26 正餐推荐预测与实测血糖分离

- `GET /api/v1/glucose-records/summary` 的 `week.points[]` 增加 `predictedAvg`（可空，mmol/L，一位小数）与 `predictionCount`（0–3）。实测 `avg/count` 和周 `avg/max/min` 语义不变。
- 预测只取当前用户、日期区间内未删除的早餐/中餐/晚餐 `meal_record.predict_suggest`（按推荐吃法），有效范围 `0 < value < 40`；按当天已有有效正餐取平均，不以零补齐，不回退 `predict_now`，无有效值时为 null/0。
- 记录页保留九时段录入入口；曲线横轴固定六个实测节点。绿色参考虚线依次连接早前实测→早后推荐预测→中前实测→中后推荐预测→晚前实测→晚后推荐预测，包含早后到中前、中后到晚前的连接。餐后预测用白底空心点显示，餐前继续使用实测实心点。缺失值跳过，不填零、不把餐后实测当作预测；没有正餐预测时不绘制参考虚线。实测曲线最后绘制，使用更粗实线和实心点；周预测日均线语义不变。
- 记录页右上角“已记”按九时段计数，六个有效实测和三个已保存正餐每时段计一次，分母 9。预测不写入 glucose_record，不混入实测均值、最高/最低值或血糖告警。正餐保存状态与预测图例使用绿色。
- 周曲线分别绘制实测日均值和推荐预测日均值；缺失预测保留空值。无需新建表或迁移已有数据。
# 2026-10-26 食品重复新增后的删除

食品唯一性限定为未删除食品的 `(category_code, food_name)`；历史已删除行不占用名称。V44 使用可空生成列 `active_name_marker`（未删除为 1，已删除为 NULL）替换旧的 `(category_code, food_name, is_deleted)` 唯一索引。反复新增/识别、删除同名食品不再触发唯一键冲突；保留所有历史行、营养快照和照片来源关联，删除仍一次性写 is_deleted/deleted_at/deleted_by。管理端删除 API 及权限不变。
# 2026-10-26 九时段进度、正餐照片与个人资料输入

- 记录页“已记”恢复九时段：六个有效实测 + 三个已保存正餐，每时段最多计一次，分母 9。曲线仍保留六个实测横轴及独立推荐预测，实测统计不混入预测。
- 新增 `GET /api/v1/meal-records/images/{mediaId}`，必须 C 端登录，仅当前用户自己未删除饮食记录所关联的可用 MEAL 图片可读取；校验用户/媒体/饮食记录归属、状态、MIME、大小及存储 provider/bucket。返回图片二进制，no-store/nosniff；不开放桶、不返回签名密钥。对象缺失为 404，存储连接异常沿用业务错误。
- 饮食详情 mediaId 不变，mediaUrl 改为上述稳定相对路径。小程序使用当前 API 地址携带 Bearer 下载为临时图片，点击预览本地图片；切后台/卸载/换账号时使旧请求失效并回收临时文件，失败提供重试。
- 手机号码只能经现有验证码绑定接口修改，资料页点击号码行跳转账号安全并展开绑定面板；返回后只刷新号码，不覆盖其他未保存资料。
- 确诊时间沿用 diagnosedYm/YYYY-MM，使用年月日期选择器，不允许晚于当前月；用药沿用 medication/最长256字符，常见名称多选加“其他”输入，不自动推荐、添加药物或剂量。旧自由文本原样保留到用户主动修改，切换糖尿病类型不清除已有用药。无需数据库迁移。

- 社区评论审核补充：GET /admin/v1/community/comments 分页列出评论的 AI 审核结果，含已被隐藏的评论（status=SKIPPED/PENDING/REVIEWING/DONE、verdict=PENDING/PASS/REJECT/ERROR、hidden=0/1、keyword 匹配正文或作者昵称且最多80字、pageSize 上限50），要求 content:news:list。列表不过公开可见性过滤，文章事后下架也不影响历史评论出现在审核视角；返回原文、所属文章、作者社区号与昵称，以及 aiCategory/aiSeverity/aiConfidence（仅 REJECT 有值）、aiReason、aiModel、aiPromptVer、hidden。
- 误杀兜底：POST /admin/v1/community/comments/{id}/restore 仅把 is_hidden 归零，不改写 ai_verdict（保留机器判定与 ADMIN/RESTORE 日志），幂等；要求管理员角色与 content:news:edit。评论为先发后审，AI 判 REJECT 立即隐藏；ai_verdict=ERROR 的评论不隐藏（模型故障不应让社区停摆）但也不算通过，运营需按「AI 判定：异常」复查。
- 管理端页面：文章审核沿用 GET/POST /admin/v1/community/articles 与 review/retry-ai；评论审核对应「社区评论管理」页，数据来自上述列表接口。
- C 端补「我的评论」：GET /api/v1/community/comments/mine 分页返回本人发出的评论与回复（pageNum/pageSize，上限50），新的在前。刻意不过公开可见性过滤：被 AI 隐藏（is_hidden=1）的评论本人仍可见并由前端标注「已被系统隐藏」，避免用户以为没发出去；文章被删除或下架时记录仍返回、由 articleAvailable=false 表达，不整条吞掉。返回 id/newsId/articleTitle/articleAvailable/content/createdAt/rootCommentId/replyToCommentId/hidden/replyCount/likeCount。本人主动删除（is_deleted=1）的评论不返回。点击条目按 news-detail?id=&comments=1&commentId= 定位高亮。
# 社区内部结构与持久化统一（2026-10-28）

community 按 `controller / dto / entity / mapper / service / support` 分类；原平铺类的 Java 包引用同步迁移。API 请求路径、HTTP 方法、JSON 字段、鉴权规则、错误码及分页格式不变，小程序与管理端无需改接口调用。原 Service 内的请求/响应 record 移入 dto；数据库访问统一使用现有 MyBatis-Plus 和 Spring 事务，查询参数使用命名绑定，复杂列表条件通过类型化查询对象传递。保留评论/私信请求幂等、回复线程、可见范围、举报通知、事务行锁、审核版本校验及 `FOR UPDATE SKIP LOCKED`。不新增或修改数据库迁移。

## 2026-11-19 小程序按钮打开支付宝沙箱收银台

- 小程序充值入口统一创建PAGE订单，移除扫码选项和二维码展示。付款页提供“前往支付宝沙箱付款”，通过新收银台页面的web-view尝试打开官方签名URL；页面路由只传订单号，由当前账号重新获取本人订单链接，禁止在路由参数中传登录Token、任意外部URL或整条签名URL。
- 收银台只接受固定支付宝沙箱网关的alipay.trade.page.pay链接。返回付款页后重新读取订单并主动查单，网页加载、网页消息和返回动作不作为付款成功证据。历史QR订单仍能查支付状态，待付款旧单提示重新创建网页订单。
- 收银台显示期间每5秒调用已有refresh主动查单，同一页面请求互斥，离页停止；网页每次加载也会触发一次查单。仅本人后端订单达到PAID后移除网页、展示到账结果及“返回付款页”按钮，并弹出一键返回提示。订单关闭显示关闭提示；轮询最多持续到订单到期后1分钟且上限16分钟。没有新增接口或支付成功的前端确认参数。
- 微信业务域名校验同时影响目标页及重定向，开发者工具展示不代表真机可用；遇到web-view加载错误提供返回和重试，真机支付宝页面能否打开尚需实际验证。没有新增后端接口或数据库迁移。

## 2026-11-18 支付宝沙箱网页账号付款

- `POST /api/v1/wallet/recharge-orders` 增加可选 `paymentMode`，取值 `QR` 或 `PAGE`，省略时保持扫码模式。请求编号重试须保持金额和付款方式一致，每笔订单固定一种付款方式。
- `POST /api/v1/wallet/recharge-orders/{orderNo}/payments` 增加 `paymentMode`、`pageUrl`。PAGE 模式使用支付宝官方 SDK `alipay.trade.page.pay`、`FAST_INSTANT_TRADE_PAY` 生成签名网页收银台 URL，二维码字段为空；QR 模式保持原有返回值。仅订单本人可获取，no-store，已支付或已关闭订单不返回付款链接，过期订单拒绝生成新链接。
- 小程序提供网页账号付款与扫码付款选择。网页链接复制到电脑浏览器，在支付宝沙箱页面输入买家测试账号和支付密码；项目页面不接收支付宝账号密码。订单详情再次付款仍使用订单原付款方式。
- 生成或打开链接不代表支付成功。复用原验签通知、主动查单、订单行锁和唯一流水入账流程，金额与商家由服务端确定。V80 为已有充值订单补充默认 QR 付款方式，无余额变更。

## 2026-11-18 提现状态刷新与支付宝沙箱转账

- 提现继续先冻结问诊收入、管理员审核、审核后第5个工作日出款；充值资金不能提现。充值沿用原支付宝沙箱二维码和验签查单闭环。本轮仅固定沙箱环境，不提供正式资金出款。
- POST /api/v1/wallet/withdrawals 与医生端同名POST请求增加必填 payeeUserId（支付宝沙箱买家UID，2088开头16～32位数字，不能等于付款商家PID），原amountCents至少10分。请求编号重试须与金额、收款UID一致。金额、商家与应用由服务端确定并固化快照。
- POST /api/v1/wallet/withdrawals/{no}/recipient {payeeUserId}：本人待审核/待发放且尚未开始出款时补充收款账号，兼容旧模拟申请；医生端提供相同本人身份入口。补充账号不修改审核结果、预计日期或冻结金额。
- POST /api/v1/wallet/withdrawals/refresh：只查询本人已开始出款的沙箱订单，不提交新转账，不提前到期发放；随后GET摘要和记录读取最新状态。医生后台同能力。管理端POST /admin/v1/doctor-withdrawals/{no}/refresh只刷新指定订单；既有/payout改为到期后实际沙箱转账。
- 原四种主状态保留，增加payeeUserId、transferState（NOT_STARTED/PROCESSING/WAITING/UNKNOWN/SUCCESS/FAILED/LEGACY）、transferErrorCode、transferStartedAt和lastTransferAt字段。COMPLETED结合provider区分历史本地模拟与支付宝沙箱到账，不混淆两者。摘要增加transferEnabled；所有接口鉴权、no-store。
- 使用alipay.fund.trans.uni.transfer，固定out_biz_no=提现订单号、TRANS_ACCOUNT_NO_PWD、DIRECT_TRANSFER；先查alipay.fund.trans.common.query，未找到才允许到期的发放任务使用同一编号提交。只接受SDK验签的查询结果，核对订单、金额、商家快照、收款UID（响应包含时），SUCCESS才清冻结并写唯一PAYOUT流水。明确FAIL/CLOSED退回冻结款；未知、超时、验签/校验失败保持冻结等待核对，不伪造成功。外部网络调用在数据库事务外。
- V78新增转账快照、租约/重试信息与仅追加诊断记录；历史已完成模拟记录保留LEGACY，未出款旧单需本人补充收款UID后才能走沙箱。小程序提现页提供刷新状态、下拉刷新和前台恢复刷新；结果从服务端读取。

## 2026-11-18 认证医生筛选未接诊求助

- GET /api/v1/consultations增加可选布尔unclaimedOnly，默认false，兼容旧客户端。仅审核通过的医生可使用true；其他身份返回403。未接诊筛选仅用于求助广场，不与mine/assigned组合。
- true同时限制status=WAITING与doctor_user_id IS NULL，与topic及hideMine叠加；列表及总数复用MyBatis XML条件，在分页之前过滤。已接诊/已出单/已关闭及异常已绑定医生记录不进入未接诊列表。
- 小程序求助广场仅为已认证医生显示“全部求助/未接诊”筛选，切换重置分页，加载更多保留条件。返回认证页或详情后重新核对医生身份；换账号或认证失效后清除该筛选，迟到请求不得覆盖新条件。

## 2026-11-27 餐食识别改为食材级拆分（V99 / V100）

- 提示词 v2（`V100__meal_analysis_prompt_v2.sql`，`MEAL_ANALYSIS` 版本号 2，v1 停用）：由「一个菜品作为一个食品」改为**按食材拆分**，葱姜蒜等配料也拆、同一食材只出现一次；油/糖/淀粉与酱油/料酒/醋等调味液体不输出（服务端不计这部分）。
- 识别响应 `items[]`、保存请求 `items[]`、按日查询的明细三处**同时新增**可选字段：`dishName`（所属菜品名，≤64 字，null=无分组信息）、`role`（`MAIN`|`SEASONING`）、`cookMethod`（`炒|炸|煎|烤|蒸|煮|炖|凉拌|生食|其他`，不在白名单内为 null）。三字段只用于展示与用户纠正，**不参与升糖负担判定**（判定仍只看 per100gGL 与份量修正，规则引擎未改）。
- 明细条数上限由 12 提到 **24**（食材级拆分后一餐十几样常见）；超过 24 条仍按「识别结果格式不正确」拒绝。
- 服务端归一化：`dishName` 走 NFKC + 空白折叠 + 截断 64 字，空串归 null；`role` 只认 `MAIN`/`SEASONING`（大小写与空白容忍），其余按主料；`cookMethod` 不在白名单内落 null（不猜成「其他」）。
- 保存链路落库到 `meal_food_item.dish_name` / `item_role` / `cook_method`（`V99__meal_food_item_dish_role_cook.sql`，三列均可空）。**老数据不迁移**：V99 之前的历史明细是菜品级，三列为 NULL，读侧把 NULL 当「没有分组信息」。
- 老客户端（不带三字段）保存时由识别快照回填（`MealSnapshotMatcher`），用户改过的值优先——升级前后同一顿饭的明细排版不会突然散开；不带 `analysisToken` 时三字段保持为空，不影响保存。

## 2026-11-27 饮食分析不再对量做判断（V101）

产品决策：照片估不准克重，把误差换算成「少吃半碗」等于把识别噪声当饮食指导。接口语义收敛为两件事——是否建议食用（三档）+ 食物营养事实。

- `tier` 取值不变（LOW / MODERATE / HIGH / UNKNOWN），但**档位只由每 100 克 GL 决定**：服务端不再按份量挪档，`baseTier` 恒等于 `tier`（字段保留以兼容老前端，可忽略）。
- 整餐结论改为**取最差一档**：`worstTierOf(items)`，UNKNOWN 不参与；全为 UNKNOWN 时整餐才是 UNKNOWN。`worstRuleCode` 指向第一个达到最差档位的条目。
- `focusReason` 只剩 `INTRINSIC`；`PORTION` 已从常量与响应中移除（`focus` 仍可能为空）。
- 标签文案改为「建议食用 / 适量食用 / 不建议食用 / 信息不足」；`advice_low/moderate/high/unknown` 与 11 条规则文案重写（`V101__meal_suitability_texts_without_portion.sql`），不再出现「半碗 / 减少份量 / 注意份量」。
- `carbsG` 只用于营养展示与整餐合计，不参与判定。克重（`weightG`）仍可录入，仅用于把每 100 克营养折算成这一餐的实际摄入。
- 配置键 `focus_text_portion` 已删除；`meal_portion_adjust_rule`、`meal_carb_share_threshold`、`meal_unknown_skip_enabled` 保留在库、代码不再读取（remark 标「已失效」）。
- 前端：识别结果页最上方新增营养卡（整餐碳水/热量 + 每样每 100 克的碳水/热量/GL），移除「份量」编辑与「（随份量变化）」提示。

## 健康档案：生日/年龄派生与独立编辑页（V103）

- `GET /api/v1/users/me` 的 `health` 新增 `birthDate`（ISO 字符串，仅年月精度也补 `-01`）、`birthPrecision`（0 年月 / 1 年月日）、`bloodType`（0 未知 / 1 A / 2 B / 3 AB / 4 O）、`bloodTypeText`、`residence`、`occupation`。`age` 改为按 `birthDate` 实时派生，仅无生日时回退 `user_health.age`，两者都无返回 `null`。
- 新增 `PATCH /api/v1/users/me/health-profile`，请求体 `{birthDate, birthPrecision?}`：字段缺失或 `null` 不修改；`birthDate: ""` 清空生日并同时清空派生年龄；`YYYY-MM` / `YYYY-MM-DD` 分别按年月、年月日保存（`birthPrecision` 由服务端按格式推断，入参仅作兼容）；两个字段都未提供返回 400「至少提交一个待修改字段」；响应为保存后的 `HealthView`。
- `PUT /api/v1/users/me/health-profile` 扩展：`birthDate`、`birthPrecision`、`bloodType`、`residence`、`occupation` 采用「`null`=不修改、显式空值=清空」，与旧字段「`null`=清空」并存，旧客户端不携带新字段时不会误清；`birthDate` 为 `""` 时 `birthPrecision`、`age` 一并置空。
- `age` 入参三态（兼容旧客户端）：请求携带 `birthDate`（含 `""`）时忽略 `age`，按最终生日计算；未携带 `birthDate` 且库中已有生日时忽略 `age`；未携带 `birthDate` 且库中无生日时兼容写入 `age`，避免旧客户端保存「成功但静默丢失」。
- 生日校验：只接受标准 `YYYY-MM` / `YYYY-MM-DD`；下限 `1900-01-01`，上限 `Asia/Shanghai` 当天且含当天；不存在的日期（02-30、非闰年 02-29）、越界与未来日期返回 `BIZ_REJECTED`，文案分别为「请输入正确的日期」「出生日期不能晚于今天」。
- 已知限制与边界：管理端 `AdminUserService` 已改为按生日派生年龄（与 C 端同源），仅「无生日」用户仍回退库中存量 `age`，跨年后未再保存会有偏差；AI 工具 `HealthProfileTools` 不暴露生日、精度、血型、居住地、职业，保留 `age` 时使用派生值。
- 前端：个人信息页只保留头像、昵称、出生年月、只读年龄、电话、个性签名，生日改走 PATCH，不再调用全量 PUT；新增 `pages/health-edit` 承载健康字段与性别（性别属 profile 域，走 `PATCH /api/v1/users/me/profile`）；`pages/health-archive` 改为只读看板，移除血糖与小结模块，并合并医院病例列表（ALL/MINI/HOSPITAL 筛选）。

## 餐食成分标签归因（V122 / V123，2026-12-07）

**GL 下线（只停填，不删字段）**

- `POST /api/v1/meal-suitability/preview` 与餐次详情中的 `items[]` 仍保留 `per100gGl`、`giSource`、`giReliability` 三个字段，但**恒为 `null`**；`giValue` 保留（历史快照只读）。判定不再使用 GL：`V123` 停用 `2026.11.1` 版本全部 GL 规则。
- 适食规则新增 `metric=TAG`：按 `food_suitability_rule.tag_code` 与明细 `tagCodes` 匹配，档位由标签决定；`chk_fsr_metric` 已扩展 `TAG`。当前启用版本 `2026.12.1`（`ADDED_SUGAR→HIGH`、`REFINED_CARB/HIGH_STARCH_VEG/FRIED→MODERATE`、`FIBER→LOW`，`HIGH_FAT_PROTEIN` 不参与定档）。
- `resolveRuleVersion`：请求的 `ruleVersion` 存在但规则已全部停用（如 `2026.11.1`）时**回退到最新启用版本**，不再抛错；版本完全不存在仍返回 `BIZ_REJECTED`「规则版本不存在」。
- `missingFields` 取值收敛为「食品库未匹配」「每100g碳水」，**不再标记 `GI`**（GL 下线后 GI 不参与任何规则）。

**成分属性标签（服务端唯一权威）**

- `MealAnalysisDtos.Item`（`POST /api/v1/meal-analysis`）新增 `tagCodes[]`、`tagLabels[]`；`tagLabels` 与 `tagCodes` 同序，供前端直接展示。
- preview 响应 `items[]` 新增 `tagCodes[]`、`tagLabels[]`；详情响应 `items[]` 新增 `tags[]`。
- 标签只能由服务端派生（库命中 `food_tag_rel` → `food_alias` 别名 → 品类/做法规则兜底），**模型与客户端提交的标签一律被覆盖**。可取值：`ADDED_SUGAR|REFINED_CARB|HIGH_STARCH_VEG|FRIED|HIGH_FAT_PROTEIN|FIBER`。

**归因（attribution）**

- preview 响应与餐次详情新增顶层 `attribution{level, copyKey, drivers[]}`；`level ∈ CLEAR_RISK|NO_CLEAR_RISK|INSUFFICIENT`，`drivers[]` 为 `{tagCode, tagName, foodNames[]}`，按归因优先级排序。
- `INSUFFICIENT` 为第三态，**不得当作「无风险」使用**：当超过一半明细未命中食品库（或历史行 `tag_codes` 为 `null`）时返回该态。历史餐次不重算、不回填。
- 预览与详情两条链路的 `libraryMatched` 口径一致：`tagCodes != null && libraryStatus != UNRESOLVED`。

**克重可选**

- 识别与保存均允许 `weightG` 为空：为空时不计入整餐碳水/热量合计，前端展示「克重未填」；识别告警改为「未识别到重量，可手动补充」。
- 非空但不在 `(0, 5000]` 的克重仍为非法输入，前端阻止保存。

## 饮食建议三层化（V130，2026-12-08）

**分层与判定口径**

| 层 | 回答的问题 | 判定来源 |
|---|---|---|
| L1 单项 | 这道菜该不该吃 | `food_suitability_rule`（`metric=TAG`）→ `items[].tier` / `adviceText` |
| L2 整餐结构 | 这一餐搭得对不对 | 主食过量 / 无蔬菜 / 无蛋白 / 高淀粉蔬菜当菜 |
| L3 情境 | 此刻适不适合这么吃 | 餐前血糖（按 `diabetesType` 分档）、正餐 vs 加餐 |

- 优先级固定：**安全（餐前血糖）> 结构缺失 > 单项标签 > 正向结论**；`advices[]` 顺序即优先级，**最多 3 条（1 主 + 2 次）**，`advices[0].primary=true`。
- 主食过量 = 主食（`category_code=1`）合计克重 **> 200g**，**或** 主食碳水 / 整餐碳水 **≥ 65%**，两者**取或**；两条都中时 `reasonText` 会同时写出两个条件。阈值取自 `meal_suitability_config`（`structure_staple_weight_max_g` / `structure_staple_carb_ratio_max`）。
- 无蔬菜 = 明细中没有 `structure_veg_category_codes`（默认 3）的项，**且整餐碳水 > 30g**（`structure_veg_required_carb_min_g`）；碳水太低的一餐不提示。
- 无蛋白质 = 明细中没有 `structure_protein_category_codes`（默认 2/5/6）的项，**仅正餐判定**。
- 高淀粉蔬菜当菜 = 任一明细带 `HIGH_STARCH_VEG` 标签（提示计入主食）。
- 血糖分档：餐前血糖 **≥ 7.0 偏高**、**≥ 10.0 过高**；阈值按 `diabetesType` 分键（`glucose_premeal_warn_diabetes_{0..4}` / `glucose_premeal_high_diabetes_{0..4}`）。**当前各型默认值相同，仅为占位**：`context.glucoseThresholdPendingReview=true` 表示**最终阈值须由内分泌医生按糖尿病类型确认（妊娠/1 型另配）**，医生给值后只改配置行与 `glucose_threshold_pending_review`，不改代码。

**新增响应字段（只增不改）**

- `advices[]`：`{code, scope, level, leadText, actionText, reasonText, primary}`。
  - `code ∈ GLUCOSE_HIGH|GLUCOSE_WARN|STAPLE_OVER|NO_VEG|NO_PROTEIN|STARCH_VEG_AS_DISH|ITEM_HIGH|ITEM_MODERATE|INFO_MISSING|LOW_CONFIDENCE|BALANCED|SNACK_RISK|SNACK_OK`
  - `scope ∈ MEAL|ITEM|GLUCOSE|SNACK`；`level ∈ HIGH|MODERATE|LOW|UNKNOWN`（与 `items[].tier` 同一套词汇）。
  - `leadText` / `actionText` 取自配置 `struct_<code小写>_lead` / `struct_<code小写>_action`，支持 `{itemCount}`（项数）与 `{glucose}`（餐前血糖值）占位符。
  - `reasonText` 固定为「依据：<数据句>。**以上结果为基于食物分类与营养数据的通用参考，不构成医疗建议；具体饮食请遵医嘱。**」——免责声明**每条建议都带**，不依赖前端折叠区展示。
- `structures[]`：`{code, name, level, detail}`，**全部命中的判定项**（可多于 3 条），供「查看依据」逐条展开；未命中的项不返回。
- `context`：`{nodeCode, mealType, preMealGlucose, diabetesType, glucoseWarnThreshold, glucoseHighThreshold, glucoseThresholdPendingReview}`。
  - `mealType ∈ MAIN_MEAL|SNACK`：`breakfast|lunch|dinner` 为正餐，其余节点（含 `nodeCode` 缺省）按加餐处理。
  - `preMealGlucose`：只取**同一记录日 + 该餐次餐前节点**（`before_breakfast|before_lunch|before_dinner`）的值；未记录为 `null`，**不拿其他时段或历史值凑**。preview 无记录日字段，按服务端当天取。

**加餐：只判风险标签**

- `mealType=SNACK` 时**不做结构判定**（不判主食/蔬菜/蛋白质），只按单项标签风险输出一条轻量话术：有 HIGH → `SNACK_RISK`；仅 MODERATE → `SNACK_RISK`；全部 UNKNOWN → `INFO_MISSING`；其余 → `SNACK_OK`。

**preview 的只读边界变化**

- 2026-12-08 起 preview **只读**血糖记录与健康档案（餐前血糖、`diabetesType`），仍**不写库、不调大模型**；健康档案缺行时**不建行**（直接按「未填(0)」处理）。

## AI 回复语音播报（TTS，V135，2026-12-09）

**两个接口，客户端只做「按一下播报」和「读缓存」**

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `POST` | `/api/v1/speech-syntheses` | 入参 `{text, voice?}`，返回 `{assetKey, audioUrl, chars, cached, voice, format, segments:[{assetKey, audioUrl, chars}]}` |
| `GET` | `/api/v1/speech-syntheses/{assetKey}` | 返回音频字节流，`Content-Type` 按实际格式（`format=mp3` → `audio/mpeg`；`Cache-Control: private, max-age=604800`） |

- **播报粒度是整段，但长回答会分段**：客户端把该轮 AI 回复的整段文本一次提交，服务端按 **首段 80 字、之后每段 240 字**（`ai.speech.tts.first-segment-chars` / `segment-chars`）在句末切成多段，每段一条独立音频，`segments[]` 按原顺序返回；各段在服务端**并发合成**（`synthesize-parallelism=4`），客户端顺序连播（只播 `segments[0]` 等于念不完整）。
- **客户端超时要按「段数」放宽**：接口在全部段合成完才返回，小程序侧 `synthesizeSpeech` 用 **60 秒**；按 30 秒会在 8 段以上必超时，表现为「只播了一部分」。
- **上游是百炼原生接口**：`POST {ai.speech.tts.native-base-url}{native-path}`（`/api/v1/services/aigc/multimodal-generation/generation`），body `{"model":"qwen-audio-tts","input":{"text":…,"voice":…,"format":"mp3"},"parameters":{"rate":1.2}}`；**兼容层没有 TTS**（`/compatible-mode/v1/audio/speech` 是 404）。上游回的是 OSS 临时地址，服务端再下载一次取字节。
- `text` 上限 **2000 字**（`ai.speech.tts.max-chars`）：这是「一条回答最多念多少」的安全网，超长时在最后一个句号/问号/感叹号/分号处截断，不切半句；**它不决定单次上游请求的长度**（那由 `first-segment-chars` / `segment-chars` 决定），所以调大它不会让单次合成变慢。历史上这里是 600，把一条 892 字的回答截在「第二步：等待 15 分钟复测血糖」处，用户听到一半就没声了。`voice` 缺省取配置 `longanhuan_v3.1`，请求里可覆盖。
- **缓存键 = 内容指纹，按段计算**：`sha256(段文本|voice|model|format)`；命中直接返回同一 `assetKey`（`cached=true`），音频走对象存储 + `tts_audio_asset` 索引，落盘后 30 天过期清理（`ai.speech.tts.cache-days`）。
- **限流**：每用户 **6 次/分钟**（`ai:tts:rate:{uid}`）+ **100 次/天**（`ai:tts:quota:{uid}:{yyyyMMdd}`，只计缓存未命中的真实合成）；**一次请求只计一次**，与分几段无关；超限 `429`。
- **失败语义**：`text` 为空/纯符号 → `400`；上游不可用/未配置文本模型 → `503`（客户端提示「稍后再试」，不重试）；`assetKey` 不存在或未就绪 → `404`；同一文本并发请求只有一个占位者真正合成，其余轮询等它就绪（单飞）。
- **客户端设置项**（`GET /api/v1/users/me` 的 `settings`，沿用 `PUT /api/v1/users/me/settings` 更新）：`ttsAutoPlay`（默认 `false`，每次回答后自动播报）、`ttsVoice`（默认 `cherry`）。自动播报默认关闭，用户主动开启后才自动读。
- 语音输入侧不变：`POST /api/v1/speech-transcriptions`（ASR，音频分段拼接）仍是独立的识别链路，与本节的合成链路互不复用。
