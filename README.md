# 看一会儿 · 云盘动画播放器（Android TV）

给小朋友看百度网盘里的动画片，并且**能限制看多久**的电视播放器。

不是投屏、不是投屏盒子：APK 直装电视/盒子，自己读网盘、自己播、自己管时间。

---

## 一、它解决什么问题

网盘 App 的 TV 版没有"到点就停"的能力，小孩自己点就能一直看。这个 App 把两件事绑在一起：

- **只看一集**：播完这一集立刻结束，不回列表、不自动连播下一集
- **每天限时**：从开始播放计时，到点自动暂停并退出，最后 60 秒右上角会变红倒数

两种模式都还会叠加一层**每日总时长**的硬上限，以及**结束后冷却时间**（防止小孩马上重开一集）。

到点后回到首页会看到全屏的"今天看够啦"，只有输对家长密码才能解除。改设置、退出播放页、加时间，也都需要密码。

---

## 二、功能一览

| 模块 | 说明 |
|---|---|
| 扫码登录 | 电视上显示二维码，手机百度网盘 App 扫一下确认，不用在电视上打字 |
| 文件浏览 | 只在网盘里显示文件夹和视频文件，按"集数"自然排序（第2集排在第十集前面） |
| 本地 / U 盘 | 走系统目录选择器（SAF）授权一次即可长期读取；U 盘插上后在选择器里选它的盘符。盒子没有文件选择器时自动退回"直接读路径"，优先挑 U 盘挂载点 |
| 分辨率适配 | 尺寸全部走 `values/dimens.xml`；`values-sw540dp` 是电视/大屏的一套值，手机上自动用小一号的紧凑值，竖屏横屏都排得下 |
| 触控 | 手机上可以直接用手指点：列表项、卡片、进度条都能点，播放页点画面叫出/收起控制条；遥控器操作完全保留 |
| 播放 | ExoPlayer（Media3），支持 mp4 / mkv / ts / flv / m3u8 等常见格式，自动记住每集的播放进度 |
| 播放器操作条 | 进度条（可拖动 / 遥控器每按走 1%）、上一集 / 播放暂停 / 下一集、本次时长 −5/+5 分钟、直接进家长设置；4 秒不动自动收起，按任意键或点屏幕唤回。画面发闪时按「菜单」键可切换兼容渲染（TextureView） |
| 家长控制 | 只看一集 / 每日限时 / 每日总时长 / 休息间隔 / 4 位数字密码 |
| 界面 | 纯遥控器操作，方向键 + 确认键，焦点高亮；无触摸依赖 |

---

## 三、编译

环境：JDK 17 + Android Studio（Koala 及以上）或命令行 Gradle 8.7。

```bash
cd KidsPanPlayer
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

用 Android Studio 打开根目录直接 Run 也可以。

`local.properties` 里需要指向本机 SDK：

```properties
sdk.dir=/Users/<你的用户名>/Library/Android/sdk
```

---

## 四、装到电视上

三种方式，任选：

1. **U 盘**：把 `app-debug.apk` 拷到 U 盘，插电视，用电视自带的文件管理器安装（需允许"未知来源"）。
2. **adb**（同一个局域网）：
   ```bash
   adb connect 192.168.x.x:5555
   adb install -r app-debug.apk
   ```
3. **电视助手类 App** 推送安装。

装好后在电视桌面会出现「看一会儿」的图标和横幅（LEANBACK_LAUNCHER），遥控器选中即启动。

---

## 五、首次配置（三步）

### 1. 扫码登录

首页点「选择动画」→ 会自动跳到扫码页。

电视屏幕左边出现二维码，手机上：

> 打开「百度网盘」App → 右上角「+」→ 扫一扫 → 扫描电视上的码 → 点「确认登录」

二维码 3 分钟有效，过期点「刷新二维码」。扫完电视会自动登录并返回。

> 扫码登录走的是和网盘网页版同一套接口，登录后保存的是本机的登录凭据（BDUSS + bdstoken），只存在电视的 SharedPreferences 里，不上传任何第三方服务器。
>
> 不方便扫码时，也可以点「手动填 Cookie」填 BDUSS / STOKEN 做备用。

### 2. 选动画目录

进入网盘后，一级级点进放着动画片的文件夹，然后按遥控器上的「**设为动画目录**」按钮（或遥控器「菜单」键）。

建议这样组织：

```
/动画/小猪佩奇/第01集.mp4
/动画/小猪佩奇/第02集.mp4
...
```

**一个文件夹 = 一部动画 = 一个播放列表**，文件夹里的视频按文件名自然排序当作第 1、2、3 集。所以一集一个文件是最省心的用法。

### 3. 设限制

首页 →「家长设置」（输密码，默认 `0000`）：

- **限制方式**：只看一集 / 每天限时
- **单次时长**：5～180 分钟（限时模式用）
- **每日总时长**：0～600 分钟，0 = 不限
- **休息间隔**：看完后锁多久才能再看，0 = 不锁
- **修改密码**：改成自己的 4 位数字

---

## 六、遥控器操作

| 位置 | 按键 | 作用 |
|---|---|---|
| 首页 | 方向键 / 确认 | 选卡片 |
| 列表 | 确认 | 进文件夹 / 开始播放 |
| 列表 | 菜单键 | 把当前文件夹设为动画目录 |
| 列表 | 返回 | 回上一级目录 |
| 播放中 | 确认 | 暂停 / 继续 |
| 播放中 | 左 / 右 | 快退 / 快进 15 秒 |
| 播放中 | 返回 | 退出（**需要家长密码**） |

---

## 七、家长控制的实现要点

都在 `PlayerActivity.kt` 里，逻辑很简单，方便你自己改：

1. 只累计**真正在播**的时间（`player.isPlaying` 时才加），暂停、缓冲都不算，避免"卡住也算钱"。
2. 单次上限 = `min(单次时长, 每日剩余额度) + 家长加的时间`。
3. 每 500ms 检查一次，到点 → 保存进度 → 记录今日时长 → 暂停 → 写冷却锁 → 弹结束面板。
4. 「只看一集」模式下监听 `STATE_ENDED`，不自动续播，直接走同一个结束流程。
5. 冷却锁写在 SharedPreferences 里（带绝对时间戳），退出 App、重启电视都还在。
6. 首页 `onResume` 每次都会重新校验锁和时间，绕不过去。

---

## 八、已知限制（重要）

- **走的是网盘网页版接口，不是官方开放平台 API**。百度改版可能导致某天失效，届时需要更新接口参数。要长期稳定，可以改用「百度网盘开放平台」的 OAuth + `xpan` 接口（需要申请 AppKey，代码里 `CookieSource` 换成另一套实现即可，`PanSource` 接口就是为此留的扩展点）。
- **非会员账号会被限速**，高码率视频可能卡。这是百度侧的限速，App 无法绕过。
- 少量加密视频、特殊封装的 ts 可能播不了，会提示"播放失败"。
- 换 Home 键挡不住：Android TV 上任何 App 都无法拦截 HOME。这里做了兜底——`onPause` 里立即暂停并结算已看时长，所以小孩按 HOME 出去，时间是照扣的。
- 登录凭据等同于账号权限，**别在别人家的电视上登录**。

---

## 九、代码结构

```
app/src/main/java/com/kids/panplayer/
├── App.kt                     Application
├── data/
│   ├── Prefs.kt               全部本地设置 + 登录凭据
│   ├── WatchLog.kt            每日观看时长、续播进度、冷却锁
│   ├── PanFile.kt             网盘文件模型 + 自然排序
│   ├── Episode.kt             剧集模型 + 播放列表持有者
│   ├── PanSource.kt           数据源接口 + HTTP 工具
│   ├── QrLogin.kt             扫码登录（getqrcode → unicast → qrbdusslogin → bdstoken）
│   ├── CookieSource.kt        文件列表 / 取播放地址
│   └── SourceManager.kt       数据源单例
├── ui/
│   ├── MainActivity.kt        首页：今日剩余、继续观看、锁定面板
│   ├── BrowseActivity.kt      目录浏览 / 选目录 / 选集
│   ├── PlayerActivity.kt      播放 + 时长控制（核心）
│   ├── SettingsActivity.kt    家长设置
│   ├── LoginActivity.kt       扫码登录
│   ├── PinDialog.kt           遥控器数字密码键盘
│   ├── FileAdapter.kt         横条列表（旧）
│   └── FileGridAdapter.kt     海报墙网格
└── util/
    ├── Ui.kt                  dp / 焦点动效 / 时间格式化
    ├── Thumb.kt               封面/目录海报缓存
    ├── UpdateChecker.kt       GitHub Release 检查 + 下载
    └── AppInstaller.kt        调起系统安装器
```

---

## 十、在线更新（GitHub Release）

设置页里有「**检查更新**」入口，会去 GitHub Releases 拉最新版本，有新版就下载 apk 并调起系统安装器。

### 更新流程

1. App 请求 `https://api.github.com/repos/<owner>/<repo>/releases/latest`。
2. 解析 Release：tag 里的数字当作 `versionCode`，和本机版本比对；正文是更新说明；附件里找 `.apk` 下载地址。
3. 有新版 → 弹「发现新版本」对话框 → 下载（带进度）→ 调起安装器。

### 首次部署三步

1. **建仓库并推代码**：`.gitignore` 已排除 `build/`、`.gradle/`、`local.properties`、`.idea/`。
   ```bash
   git init
   git remote add origin git@github.com:<你的用户名>/<仓库名>.git
   git push -u origin main
   ```
2. **填仓库地址**：打开 `app/src/main/java/com/kids/panplayer/util/UpdateChecker.kt`，把 `REPO_OWNER`、`REPO_NAME` 改成你的 GitHub 用户名和仓库名。不填时设置页会提示「更新源还没配置」。
3. **发版**：装好 GitHub CLI 并登录（`gh auth login`），然后：
   ```bash
   ./scripts/release.sh "这一版更新了什么"
   ```
   脚本会编译 apk、打 tag（`v<versionCode>`）、推送并创建 Release、上传 apk。

   也可以在网页上手动发 Release：tag 填 `v81`（数字对应当前 `versionCode`），把 apk 拖到附件，正文写更新说明。

### 发版约定

- **tag_name**：`v<versionCode>`，例如当前 `versionCode=81` 就打 `v81`；也兼容 `v1.3.63-81`，取第一个数字。
- **versionName / 更新说明**：写在 Release 标题和正文里；正文首行也可以写 `versionCode: 81`，会被优先识别。
- **附件**：必须有一个 `.apk` 文件。

### 注意事项

- **覆盖安装要同一签名**：现在跑通用的是 debug 签名。以后换正式 keystore 之前，旧 debug 包无法被新签名包覆盖安装，需要先卸载再装。
- 电视/盒子第一次装更新包时，系统会引导允许「安装未知应用」，按提示授权即可。
- 未登录的 GitHub API 限流 60 次/小时/IP，电视上偶尔点一次够用。

---

## 十一、想自己调的几个地方

| 想改什么 | 改哪里 |
|---|---|
| 加时间按钮给几分钟 | `PlayerActivity.extendTime()` 里的 `extraMs += 10 * 60_000L` |
| 到点前多久开始红色告警 | `PlayerActivity.updateRemainLabel()` 里的 `remain <= 60_000L` |
| 按左/右快进多少秒 | `PlayerActivity.seekBy(±15_000L)` |
| 默认密码 | `Prefs.pin` 的默认值 `"0000"` |
| 默认单次/每日时长 | `Prefs.limitMinutes` / `Prefs.dailyMinutes` 的默认值 |
| 增加"允许快进"开关 | 在 `PlayerActivity.onKeyDown` 里拦掉 `DPAD_LEFT/RIGHT` 即可 |