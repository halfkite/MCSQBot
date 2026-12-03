# MCSQBot — Minecraft Server QQ Chat Bot (Fabric 26.3)

Minecraft Server QQ Chat Bot（MCSQBot）是一个用于 Minecraft（Fabric 26.3）服务端与 QQ 群聊天互通的模组（原 QQHT）。只需装在服务端，依赖 Fabric Loader 0.19.5+、Fabric API 0.161.0+26.3 和 Java 25。

## 启动和配置

1. 把构建出的 `mcsqbot-*.jar` 和对应 Fabric API 放入服务端 `mods`。
2. 首次启动后编辑 `config/mcsqbot/config.yml`（结构版本 `configVersion: 2`）。配置只含一个 `bot` 机器人对象，可选官方 QQ 或自建 QQ（OneBot 11）；一个机器人可以配置多个群，并为每个群填写备注。中文注释与配置项在同一行，管理令牌和节点共享密钥会自动随机生成。
3. 打开 `http://127.0.0.1:8777/`，粘贴 `server.web.adminToken`。在“机器人账号”中选择官方 QQ 或自建 QQ，设置群列表和密钥。保存后连接自动重载；`server.web.host` 与 `server.web.port` 修改后需重启服务端。

默认只监听本机。若从别的机器访问，请使用反向代理提供 HTTPS 与访问控制，或通过 SSH 隧道访问。不要公开管理令牌、QQ AppSecret 和互联密钥。

### 官方 QQ 机器人

在 QQ 开放平台申请机器人并开通群消息权限。网页选择“官方 QQ”，填写 AppID、AppSecret 和群 OpenID。也可直接编辑 `config/mcsqbot/config.yml` 中的 `bot`：

```yaml
bot:
  id: "main-official"
  name: "官方 QQ 账号"
  mode: official
  enabled: true
  connectDelay: 3000ms
  groups:
    - id: "群 OpenID"
      qqNumber: "数字群号"
      name: "主群"
  official:
    appId: "你的 AppID"
    appSecret: "你的 AppSecret"
    reconnectInterval: 5s
```

群 `openid` 可以通过下述一次性口令自动录入；它不是群号。用户绑定保存 `member_openid`，不是 QQ 数字号。机器人通过官方 Gateway 接收群消息，经 OpenAPI v2 发送。平台可能只推送 `@机器人` 的群消息；普通群消息是否可见取决于机器人权限。游戏主动发往群的消息也受平台主动消息规则限制，发送失败会写入服务端日志。

### 自建 OneBot 11 机器人

网页选择“自建 QQ”，填写数字群号、`onebot.apiUrl`（HTTP API 根地址）、`onebot.accessToken` 和随机的事件上报密钥 `onebot.eventSecret`。YAML 中设置 `mode: onebot`（也兼容旧写法 `mode: qq`）。将 OneBot HTTP 事件上报地址设置为 `http://服务端:8777/api/onebot/机器人ID`，每个请求添加 `X-MCSQBot-Secret` 头（同时兼容旧请求头 `X-QQHT-Secret`），值为事件上报密钥。模组使用 `/send_group_msg` 发消息，也兼容 `/api/onebot` 路径。OneBot 侧的 QQ 登录、风控和协议兼容由该实现负责。

`bot.onebot.healthCheckInterval`（如 `5s`）是 OneBot HTTP API 的可用性检查间隔。OneBot 在此部署方式下由外部程序维护 QQ 登录；模组会定期检查 API 是否恢复。

## 群指令

### 用一次性口令录入群

先启用并连接机器人，游戏内以管理员权限执行 `/mcsqbot group bind`，或在服务端控制台输入 `mcsqbot group bind`。一次性口令只在服务端控制台输出，游戏内仅提示去控制台查看。把控制台显示的 `/绑定群 群QQ号 口令` 发到目标 QQ 群；使用官方机器人时同时 @机器人，确保群消息能送达。模组从收到的事件读取官方 `group_openid` 或 OneBot `group_id`，将实际群标识和输入的数字群号分别写入 `config/mcsqbot/config.yml` 的 `bot.groups[].id`、`bot.groups[].qqNumber`，成功后口令立即失效。口令有效期为 5 分钟，一个口令只绑定一个群；绑定其他群需重新生成。新口令会取代旧口令，`/mcsqbot group cancel` 可主动取消。录入前，机器人必须已加入目标群，OneBot 必须配置好事件上报。OneBot 会核对填写的数字群号与事件中的群号；官方机器人事件仅提供群 OpenID，数字群号作为配置备注保存。

管理员账号也可用口令录入：先绑定至少一个群，再执行 `/mcsqbot admin bind`（服务端控制台输入 `mcsqbot admin bind`）。让目标 QQ 账号在**已绑定的群**发送控制台显示的 `/绑定群管理 QQ号 口令`；官方机器人同样需要 @机器人。实际成员 OpenID 或 QQ 号与输入的数字 QQ 号会写入 `commands.admins`，口令立即失效。`/mcsqbot admin cancel` 可取消。OneBot 会核对输入的 QQ 号与发送者账号；官方机器人记录输入的 QQ 号和事件提供的成员 OpenID。是否限制其他群指令给管理员，仍由 `commands.adminOnly` 控制。

手动修改 `config/mcsqbot/config.yml` 后，以管理员权限执行 `/mcsqbot reload`（服务端控制台输入 `mcsqbot reload`）重新读取配置并重连机器人。配置无效时继续使用原配置。`server.web.host` 或 `server.web.port` 变化需要重启服务端，重载命令会提示此情况。

`commands.prefix` 默认 `/`，`commands.builtin.list.name` 默认 `list`，所以群内发送 `/list` 会收到在线玩家图片。图片分开列出真人和假人，显示每名玩家按服务端本地日期累计的当天在线时长，以及服务端的平均 MSPT 和估算 TPS。累计值保存在 `config/mcsqbot/online-times.json`，服务端运行时每分钟保存一次，跨重启继续累计；超过 20 名玩家时分多张图片发送。假人分类遵循 `relay.players.fakeDetection`。未命中 MCSQBot 指令的斜杠消息（例如 `/s`）按普通群消息转发到游戏。QQ 表情转发为 `[表情]`，图片转发为 `[图片]`，普通文件转发为 `[文件]`，`.litematic` 文件转发为 `[投影文件]`。

`commands.requireMention` 可要求执行前必须 @机器人。`commands.adminOnly` 可限制群管理员、群主和 `commands.admins` 中的账号使用全部群指令；官方 QQ 的群消息若不提供群身份，需要把管理员的成员 OpenID 填入 `commands.admins`。OneBot 使用事件中的 `sender.role`。`commands.builtin.list.enabled` 控制在线查询。

群内服务端指令执行由 `commands.execution.enabled` 控制，默认关闭；开启后仍默认只允许 QQ 群管理员、群主或 `commands.admins` 中的管理账号使用。`commands.execution.presetsEnabled` 单独控制预设指令，预设保存在 `config/mcsqbot/command-presets.yml`：管理员可发送 `/指令预设添加 名称 具体指令` 添加或更新预设，用 `/指令 名称` 执行；`/指令预设列表` 查看，`/指令预设删除 名称` 删除。`commands.execution.allowDirect` 单独控制 `/指令执行 具体指令`。执行时使用服务端控制台权限，因此此功能只应对可信任的管理账号开放。游戏指令可带或不带开头的 `/`，预设名称不含空格。

官方机器人将 `commands.registerOfficial` 设为 `true` 且前缀为 `/` 时，会同步 MCSQBot 自己的群指令面板，包含绑定群、绑定群管理、已启用的 `list` 和白名单绑定指令。机器人启动及配置重载时会检查已注册的 MCSQBot 指令（并自动接管旧版 QQHT 指令面板），自动补齐、修正并删除重复面板，服务端日志会记录成功或失败；平台拒绝注册时文本指令仍可使用。管理网页的“群指令”区域也可修改这些设置。

## 多服务端互联

每个 Minecraft 服务端实例部署一份模组，`server.id` 唯一，`server.web.port` 不同，例如 8777、8778。`server.name` 是游戏消息进入 QQ 群时 `[名称]` 中的名称；`bot.groups[].name` 是 QQ 群消息进入游戏时 `[名称]` 中的名称，留空则显示 `QQ`。所有节点配置相同的 `server.cluster.secret`；每个节点的 `server.cluster.peers` 指向其它节点的网页根地址：

```yaml
server:
  id: "main"
  name: "主服"
  web:
    host: "127.0.0.1"
    port: 8777
  cluster:
    secret: "与其他节点相同的密钥"
    peers:
      - id: "survival"
        url: "http://127.0.0.1:8777"
      - id: "creative"
        url: "http://127.0.0.1:8778"
```

完整互联或中心节点拓扑均可，消息携带事件 ID 并去重，最多转发 8 跳。每个服务端实例最多配置一个机器人；不同实例可以配置不同机器人。同一套机器人凭据只应在一个节点上启用。该节点机器人的 `groups` 是群消息入口与游戏消息出口。

## 绑定与白名单

将 `whitelist.enabled` 设为 `true` 后，群成员发送 `/白名单绑定 QQ号 游戏ID`，三个部分必须用空格分隔，无需游戏内验证码。QQ 号按输入原样记录；QQ 标识取机器人收到的发送者成员 OpenID（官方）或 QQ 号（OneBot）。游戏 ID 是玩家名称，模组解析为 UUID 后，将 QQ 号、QQ 标识、游戏 ID 和 UUID 一并写入 `config/mcsqbot/whitelist.yml`。`/白名单解绑 游戏ID` 只解绑指定游戏账号，非管理员只能解绑自己的账号；管理员可解绑其他人的账号。`/白名单查询` 留空查询自己，管理员发送 `/白名单查询 全部` 可收到完整绑定表格图片。命令前缀和解绑、查询名称可在 `commands.builtin` 模块设置。`whitelist.maxBindingsPerQq` 限制每个 QQ 成员可绑定的游戏账号数。旧 `bindings.json` 首次启动时迁移到 `whitelist.yml`，旧文件保留。

`relay.chat.requireBinding` 开启后，仅绑定玩家的游戏聊天会转发到 QQ。`whitelist.syncVanilla` 开启后，绑定和解绑会执行服务器的 `whitelist add/remove`。新配置默认开启同步，已有配置保留原值；还需在 `server.properties` 中启用原版白名单。群消息进入游戏时，未绑定成员显示群昵称前 5 个字，已绑定成员显示绑定的游戏 ID，不显示 QQ 成员 OpenID。`relay` 中可分别在 `relay.chat`、`relay.events`、`relay.players` 和 `relay.filters` 控制聊天、成就、死亡、真人和假人进退服信息，设置重进冷却、退出提示延迟、假人识别模式和忽略正则。真人退出消息会等待 `relay.players.leaveDelaySeconds` 秒；玩家在等待期间重进会取消退出播报，超时未重进则正常播报。绑定与解绑事件会在已连接的节点间同步；新加入的节点尚不自动补齐历史绑定，可将 `whitelist.yml` 复制到新节点。

死亡消息过滤写在 `relay.filters.deathIgnorePatterns`，使用正则表达式匹配完整死亡消息。例如 `deathIgnorePatterns: [".*摔死了.*", ".*被仙人掌刺死.*"]`，命中任一项时不转发到 QQ；游戏内死亡消息不受影响。`relay.events.serverStart` 在开服且机器人连接后通知已绑定群，`relay.events.serverStop` 在关服时向游戏玩家和已绑定群提示，默认均开启。

`config.yml` 的 `keywords.enabled` 是总开关，默认关闭。关键词内容和群内修改权限保存在同目录的 `keywords.yml`；首次启动自动生成。示例：

```yaml
allowGroupAdd: false
adminOnly: true
rules:
  - keyword: "菜单"
    match: contains
    reply: "发送 /help 查看指令"
```

`match` 可选 `contains`（包含）、`exact`（完全一致）和 `regex`（正则）。QQ 群和游戏聊天共用这些规则；按顺序匹配，首个命中只回复一次。游戏内命中后，回复以 `[关键词]` 开头发送到全服公屏，游戏聊天原有的 QQ 转发照常执行。`allowGroupAdd` 默认 `false`，开启后可在已绑定群发送 `/关键词添加 关键词 回复内容`、`/关键词删除 关键词`；添加时使用包含匹配。`adminOnly` 默认 `true`，只允许群管理员或通过 `/绑定群管理` 绑定的管理账号修改；设为 `false` 后群成员均可修改。`/关键词列表` 可查看规则名称。群内修改会立即保存到 `keywords.yml`；手工编辑该文件后执行 `/mcsqbot reload` 生效。管理网页的“关键词”区域也可编辑权限和规则，并直接保存到此文件。

## 旧版 QQHT 自动迁移

从 QQHT 升级到 MCSQBot 时无需手动迁移文件：
- 若服务端存在 `config/qqht/` 且尚未生成 `config/mcsqbot/`，首次启动会自动将旧目录中的配置与数据文件复制到 `config/mcsqbot/`，原 `config/qqht/` 目录保留作备份。
- 若存在旧版 `config.yml`（v1 结构）、`config.json5` 或 `config.json`，模组会自动备份为 `config.yml.before-update-时间戳.bak` 并转换为 v2 格式（`configVersion: 2`），已有配置值保持不变。
- 多服互联和 OneBot 回调同时接受新请求头 `X-MCSQBot-Secret` 与旧请求头 `X-QQHT-Secret`；官方机器人指令面板也会自动把旧的 `qqht:commands:v1:group` 面板更新为 `mcsqbot:commands:v1:group`。

## 范围与参考

参考 [PF-GUGUBot](https://github.com/PFingan-Code/PF-GUGUBot) 的双向聊天、绑定、白名单、多服互联与在线查询思路，使用独立 Fabric 服务端模组实现。违禁词、待办和远程执行命令尚未实现。远程执行命令具有高权限，未纳入当前版本。

## 构建

在仓库根目录运行 `./gradlew build`（Windows 为 `.\gradlew.bat build`），可安装文件位于 `build/libs/mcsqbot-<当前版本>.jar`。开发构建需要 Java 25。

`/mcsqbot help` 会列出游戏内指令。QQ 群发送 `/help` 会得到逐行列出用法和说明的图片，可通过 `commands.builtin.help` 修改名称或关闭。启用 `whitelist.unbindOnGroupLeave` 后，成员退出任一已绑定群时解除该 QQ 成员的全部游戏绑定；官方机器人需开通群成员事件权限。`relay.events.botDisconnect` 默认关闭，开启后机器人意外断线并恢复连接时会向已绑定群报告连接曾中断。断线期间无法发送 QQ 消息。`/mcsqbot reload` 在机器人实际连上后向执行者提示成功并写入控制台。
首次启动即在 `config/mcsqbot/whitelist.yml` 创建空绑定文件。每条记录保存机器人 ID (`provider`)、QQ 号 (`qqNumber`)、实际 QQ 成员标识 (`qqId`)、游戏 UUID (`uuid`) 和游戏 ID (`gameName`)；官方机器人使用成员 OpenID，自建 QQ 使用数字 QQ 号。绑定、解绑和退群解绑都会持久保存，重启后继续生效。`commands.builtin.unbind` 可设置解绑指令名称和开关；`commands.builtin.queryBindings` 可设置本人查询指令名称和开关，默认为 `/白名单查询`。

## 开源协议

本项目基于 **GNU General Public License v3.0 (GPL-3.0)** 开源协议发布，详情见 [LICENSE](LICENSE)。
