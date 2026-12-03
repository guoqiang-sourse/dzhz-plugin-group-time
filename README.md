# 岱宗盒子 · 小组约时间

给岱宗盒子做的 Android DEX 插件。参考「匹配交友」的分享码流程，在本机汇总组员选出的空闲时间。

## 怎么用

1. 组织者填写小组名称、起始日期和日期范围，复制邀请发到群里。
2. 组员安装插件后粘贴邀请，填写昵称和空闲时段，例如 09:15–11:30。时间以北京时间为准，一天可以填写多段。跨午夜的时段拆成两天填写。
3. 组员把应答发回群里。组织者在「收集」页逐条粘贴，再到「结果」看适合开会的连续时段。
4. 可筛选至少连续 15 分钟至 3 小时。没有全员空闲时，结果会注明最多有几人能参加，并列出成员。

分享码只包含本次小组、昵称和手选时段。小组保存在插件本地，重复导入同一人的应答会更新记录。全员可用按已回复的成员计算。新版可以读 1.0.0 的旧应答码；分钟级应答需要升级后导入。

## 结构

```text
plugin/src/main/java/top/dzhz/plugin/grouptime/
├── GroupTimePlugin.kt  发起、选时段、应答收集与结果页面
├── GroupTime.kt        连续空闲与成员交集
├── Sharing.kt          邀请码和应答码
└── GroupStore.kt       本地小组与原子写入
```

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
