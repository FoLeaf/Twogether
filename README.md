<p align="center">
  <img src="./assets/readme/hero.svg" width="100%" alt="靠近点 Twogether：把日常放进两个人的小世界。可自托管的 Android 双人空间。">
</p>

<p align="center">
  <a href="#快速开始"><strong>快速开始</strong></a> ·
  <a href="#功能"><strong>功能</strong></a> ·
  <a href="#配置与部署"><strong>自托管</strong></a> ·
  <a href="./docs/ui-design.md"><strong>设计规范</strong></a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-8.0%2B-285F41" alt="Android 8.0 及以上">
  <img src="https://img.shields.io/badge/Kotlin-Compose-52634F" alt="Kotlin 和 Jetpack Compose">
  <img src="https://img.shields.io/badge/PocketBase-0.40.6-434267" alt="PocketBase 0.40.6">
  <a href="./LICENSE"><img src="https://img.shields.io/badge/License-Apache--2.0-B98958" alt="Apache-2.0 许可证"></a>
</p>

两个人各自注册账号，通过 UID 邀请对方。双方确认后，即可在同一个空间里聊天、写信、整理相册和记录纪念日。数据由你自己的服务保存。

## 花园与星夜

<p align="center">
  <img src="./assets/readme/garden-day.webp" width="100%" alt="白天主题真实界面：日记、图库、精选集和特别日。">
</p>

<details>
<summary>查看星夜主题</summary>

<p align="center">
  <img src="./assets/readme/garden-night.webp" width="100%" alt="星夜主题真实界面：日记、图库、精选集和特别日。">
</p>

</details>

## 功能

| 两个人的日常 | 实现 |
| --- | --- |
| 即时回应 | 文字、图片、语音、心情、双人问题和共同清单 |
| 慢慢表达 | 短笺、回信和定时寄信 |
| 保存回忆 | 日记、日历、共享相簿、照片、视频和[实况照片](./docs/album-motion.md) |
| 共同计划 | 特别日、倒计时和桌面小组件 |
| 自主分享 | 按需开启位置共享，按字段选择经期记录的分享范围 |
| 日夜相伴 | 跟随系统或手动切换[花园与星夜主题](./docs/ui-design.md) |

## 快速开始

客户端使用 Kotlin 和 Jetpack Compose，支持 **Android 8.0+**。基础服务使用 PocketBase 0.40.6 和 JavaScript。

准备以下工具：

- Python 3.11+、JDK 17、Android SDK 36
- [PocketBase 0.40.6](https://github.com/pocketbase/pocketbase/releases/tag/v0.40.6)
- 加入 PATH 的 `pocketbase` 和 `adb`，以及已设置的 `ANDROID_HOME`
- 一台开启 USB 调试的设备，或一个 Android 模拟器

以下命令在仓库根目录执行。Windows 使用 `.\gradlew.bat` 替代 `./gradlew`。

### 1. 启动服务

生成本次调试的邀请码。仅将它提供给测试账号使用者。

```sh
export COUPLE_INVITE_CODE="$(python -c 'import secrets; print(secrets.token_hex(8))')"
echo "$COUPLE_INVITE_CODE"
```

PowerShell：

```powershell
$env:COUPLE_INVITE_CODE = python -c "import secrets; print(secrets.token_hex(8))"
$env:COUPLE_INVITE_CODE
```

在同一终端执行迁移并启动服务。未设置邀请码时，服务拒绝新注册。

```sh
pocketbase migrate up --dir=backend/pb_data --hooksDir=backend/pb_hooks --migrationsDir=backend/pb_migrations --automigrate=false
pocketbase serve --http=127.0.0.1:8090 --dir=backend/pb_data --hooksDir=backend/pb_hooks --migrationsDir=backend/pb_migrations --automigrate=false
```

### 2. 安装客户端

打开另一个终端。连接设备后执行：

```sh
./gradlew :app:assembleDebug
adb reverse tcp:8090 tcp:8090
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

调试包默认访问设备上的 `127.0.0.1:8090`。端口转发将请求送到开发机。连接多台设备时，用 `adb devices` 查询序列号，并将命令中的 `adb` 替换为 `adb -s 序列号`。

### 3. 验证双人空间

两台设备分别注册不同账号，使用同一个邀请码。在「设置 → 绑定伴侣」中复制一方的 UID，在另一台设备发起邀请。接受邀请后，发送一条文字消息，检查另一方能否收到。

本地环境可直接验证文字聊天和配对。地图需要高德 Key。云端媒体需要独立存储服务。

## 配置与部署

| 需求 | 配置 |
| --- | --- |
| 连接自建服务 | 构建时传入 `-PcoupleServerUrl=https://couple.example.com`，替换为自己的域名。正式包仅允许 HTTPS。 |
| 使用高德地图 | 在根目录 `local.properties` 中填写 `AMAP_API_KEY`，按应用包名和签名配置自己的 Key。 |
| 配置反向代理 | 参考[基础 Nginx 模板](./backend/deploy/couple.example.com.conf)或[含媒体转发的模板](./backend/deploy/media/couple.example.com.conf)，替换域名、证书路径、上游端口和文件路径。 |
| 使用云端媒体 | 单独部署 [Go 存储服务](./backend/storage/README.md)，配置天翼授权、密钥和媒体验证接口。 |
| 运行定时信件 Go 实现 | 参考[实验服务](./backend/server/README.md)。该模块使用独立的 PocketBase 版本，基础服务无需编译它。 |

正式部署前更换邀请码，限制管理接口访问，备份数据库和媒体密钥。

发布签名通过环境变量 `COUPLE_KEYSTORE`、`COUPLE_KEY_ALIAS`、`COUPLE_STORE_PASSWORD` 和 `COUPLE_KEY_PASSWORD` 提供。请勿提交运行数据或签名文件。

## 测试

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug
python backend/tests/run.py /path/to/pocketbase
python backend/tests/motion_test.py /path/to/pocketbase
```

将 PocketBase 路径替换为本机可执行文件路径。后端测试会创建临时数据库。设置 `COUPLE_TEST_NGINX` 为 Nginx 可执行文件路径可启用代理测试。两个 Go 模块分别在各自目录执行 `go test ./...`。

## 许可与来源

- 主项目原创代码采用 [Apache-2.0](./LICENSE)。
- [媒体存储服务](./backend/storage/) 独立采用 [AGPL-3.0-only](./backend/storage/LICENSE)。驱动来源和修改说明见[模块文档](./backend/storage/README.md)。
- 离线行政区数据来自 AreaCity，保留 [MIT 授权声明](./app/src/main/assets/photo-regions-NOTICE.txt)。
- 高德 SDK 等第三方依赖及素材保留各自权利和使用条款。
