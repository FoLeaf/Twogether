# 靠近点 · Twogether

可自托管的 Android 双人空间。两个人各自注册账号，通过 UID 邀请对方。双方确认后，就能在同一个空间里聊天、写信、整理相册和记录纪念日。

- **日常互动**　分享心情、回答双人问题、定时寄信，一起完成清单。
- **共同回忆**　用日历查看记录，在相册里整理照片、视频和[实况照片](docs/album-motion.md)。
- **个人选择**　按需开启位置共享，选择要与伴侣分享的经期记录。
- **桌面小组件**　查看倒计时、日程和照片。界面随[花园与星夜主题](docs/ui-design.md)切换。

## 本地运行

Android 客户端使用 Kotlin 和 Jetpack Compose，支持 Android 8.0 及以上版本。基础服务使用 PocketBase 和 JavaScript。文字聊天和配对可以在本机验证。地图和云端媒体需要单独配置。

### 1. 启动服务

准备 [PocketBase](https://github.com/pocketbase/pocketbase/releases/tag/v0.40.6) 0.40.6、Python 3.11+、JDK 17 和 Android SDK 36。将 `pocketbase` 和 `adb` 加入 PATH，设置 `ANDROID_HOME`。下列命令在仓库根目录执行。

先生成本次调试的邀请码。仅将它提供给测试账号使用者。

```sh
export COUPLE_INVITE_CODE="$(python -c 'import secrets; print(secrets.token_hex(8))')"
echo "$COUPLE_INVITE_CODE"
```

在 Windows PowerShell 中改用以下命令。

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

打开另一个终端。Windows 使用 `.\gradlew.bat`。连接一台已开启 USB 调试的设备或启动模拟器。

```sh
./gradlew :app:assembleDebug
adb reverse tcp:8090 tcp:8090
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

调试包默认访问设备上的 `127.0.0.1:8090`。端口转发会将请求送到开发机。连接多台设备时，用 `adb devices` 查询序列号，在每条命令中把 `adb` 换成 `adb -s 序列号`。

### 3. 验证双人空间

两台设备分别注册不同账号，使用第 1 步生成的邀请码。在「设置 → 绑定伴侣」中复制一方的 UID，在另一台设备发起邀请。接受邀请后，发送一条文字消息，检查另一方能否收到。

## 配置与部署

| 需求 | 配置 |
| --- | --- |
| 连接自建服务 | 构建时传入 `-PcoupleServerUrl=https://couple.example.com`，替换为自己的域名。正式包仅允许 HTTPS。 |
| 使用高德地图 | 在根目录 `local.properties` 中填写 `AMAP_API_KEY`，按应用包名和签名配置自己的 Key。 |
| 代理服务 | [基础 Nginx 模板](backend/deploy/couple.example.com.conf) 和 [含媒体转发的模板](backend/deploy/media/couple.example.com.conf) 使用示例域名。先调整证书路径、上游端口和文件路径。 |
| 云端媒体 | 单独部署 [Go 存储服务](backend/storage/README.md)，配置天翼授权、密钥和媒体验证接口。 |
| 定时信件 Go 实现 | [实验服务](backend/server/README.md) 使用独立的 PocketBase 版本，基础服务无需编译它。 |

正式部署前请更换邀请码，限制管理接口访问，备份数据库和媒体密钥。发布签名通过环境变量 `COUPLE_KEYSTORE`、`COUPLE_KEY_ALIAS`、`COUPLE_STORE_PASSWORD` 和 `COUPLE_KEY_PASSWORD` 提供。请勿提交运行数据或签名文件。

## 测试

在开发机运行。后端测试会创建临时数据库。将最后两条命令中的路径替换为本机 PocketBase 可执行文件路径。

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug
python backend/tests/run.py /path/to/pocketbase
python backend/tests/motion_test.py /path/to/pocketbase
```

设置 `COUPLE_TEST_NGINX` 为 Nginx 可执行文件路径可启用代理测试。两个 Go 模块分别在各自目录执行 `go test ./...`。

## 许可与来源

- 主项目原创代码采用 [Apache-2.0](LICENSE)。
- [媒体存储服务](backend/storage/) 独立采用 [AGPL-3.0-only](backend/storage/LICENSE)。驱动来源和修改说明见[模块文档](backend/storage/README.md)。
- 离线行政区数据来自 AreaCity，保留 [MIT 授权声明](app/src/main/assets/photo-regions-NOTICE.txt)。
- 高德 SDK 等第三方依赖及素材保留各自权利和使用条款。
