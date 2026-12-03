# 岱宗盒子 · 小组约时间

给岱宗盒子做的 Android DEX 插件。参考「匹配交友」的分享码流程，在本机汇总组员选出的空闲时间。

## 怎么用

首次打开插件会先显示隐私说明。只有选择「同意并使用」后，插件才会打开小组页面。选择「暂不使用」可以直接返回宿主。

### 在线小组

1. 组织者点「发起在线小组」，复制邀请发给组员。
2. 组员在支持在线小组的插件中粘贴邀请，填好昵称和空闲时段后点「加密提交」。可以再次提交来更新自己的应答。
3. 组织者在创组设备打开「结果」时会自动刷新，也可手动刷新。在「收集」中可以点开成员，查看具体时段。
4. 组长从「结果」选定具体时段，勾选收件人或全选可接收成员，然后发送。已提交应答的成员使用新版打开小组后才会出现在收件名单中。对于不在可用时段内的成员，收件名单会标出其应答状态。
5. 成员重新打开在线小组时会自动查看发给自己的最新会议时间，也可以点「刷新通知」。云端为每个收件人保留一份加密通知，结束小组时一并清理。

在线应答在组员设备上加密。云端保存加密应答、随机小组和成员标识、访问凭证的哈希及过期时间。昵称和空闲时段只有创组设备能解密。清除岱宗盒子数据或换设备后，原设备的密钥无法取回。邀请创建后 30 天失效。组织者也可以通过首页的「结束并移除在线小组」撤销邀请并清除云端密文。已过期的云端记录会在后续创组时清理。

### 离线小组

组织者发出邀请，组员填写后复制应答发回。组织者将应答粘贴到「收集」页。离线小组仍可使用旧的邀请和应答码。

两种模式都使用北京时间，并支持一天多段。跨午夜的时段拆成两天填写。结果可筛选至少连续 15 分钟至 3 小时，按已回复成员计算共同空闲。

## 结构

```text
plugin/src/main/java/top/dzhz/plugin/grouptime/
├── GroupTimePlugin.kt  发起、选时段、应答收集与结果页面
├── GroupTime.kt        连续空闲与成员交集
├── Sharing.kt          邀请码和应答码
├── GroupStore.kt       本地小组与原子写入
├── OnlineApi.kt        在线收集请求
└── OnlineCrypto.kt     应答加密及组织者密钥
```

在线接口的数据库迁移在 `cloudbase/migrations/`，表拒绝客户端直连，客户端通过受限的函数提交或收集密文。

## 构建与安装

需要 JDK 21、Android SDK 37、Python 3 和 OpenSSL。

```bash
./gradlew :plugin:assembleDebug
python3 package.py plugin/build/outputs/apk/debug/plugin-debug.apk
```

在岱宗盒子中打开「插件 → 设置 → 从文件安装」，导入签名 ZIP。需要支持 DEX 插件 API v2 的宿主（版本代码至少 101）。安装后可以把「小组约时间」添加到首页。

更新时沿用原签名私钥，递增 `versionCode`。

推送到 `main` 或提交 PR 后，GitHub Actions 会上传临时签名的测试包。

1. 在同一个 PR 中同步更新 `plugin.manifest.json` 和 `plugin/build.gradle.kts` 的版本号与版本代码。稳定版版本号采用 `X.Y.Z`，两项数值均须高于最近的正式发布。
2. 在 `CHANGELOG.md` 添加对应版本的小节，如 `## [1.2.0]`，填写本次更新。Release 说明从这个小节读取。
3. 合入默认分支后，使用已配置的原签名私钥 `PLUGIN_SIGNING_KEY`，手动运行「Build plugin package」，输入清单里的版本号。版本留空时只上传测试包。

### 同步岱宗社区（可选）

在插件仓库配置 Actions 变量 `DZHZ_DISCUSSION_URL`，填写插件发布原帖的完整 GitHub Discussions 地址。将对目标讨论有写权限的 GitHub PAT 配置为仓库 Secret `DZHZ_DISCUSSION_TOKEN`。工作流会在正式 Release 有可下载的 ZIP 后，把对应说明和固定版本直链发到原帖。

如果令牌所属账号是目标仓库管理员，工作流会在该版本的跟帖下回复 `/update-market`。其他账号只发更新跟帖，并在运行摘要中给出链接，供管理员继续处理。设置 Actions 变量 `DZHZ_MARKET_WAIT=true` 可等待市场机器人回执，最长约三分钟。

如果社区同步失败，仍可保留已发布的 Release。在默认分支重跑工作流时，填已发布的版本并勾选 `discussion_only`，可以重复执行社区同步，无需重新签名发版。工作流会复用已有版本跟帖和已发送的市场命令。

作者 [guoqiang-sourse](https://github.com/guoqiang-sourse) · 基于 [岱宗盒子插件模板](https://github.com/xjtu-dzhz/dzhz-plugin-template) · [GPL-3.0](LICENSE)
