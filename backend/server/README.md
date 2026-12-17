# 主服务 Go 试点

2026-12-14 在 Debian WSL、Go 1.27.3、PocketBase 0.43.0、Nginx 1.26.3 下完成本地验证。未部署。现有生产启动方式保持不变。

## 范围和开关

使用 [PocketBase Go 扩展](https://pocketbase.io/docs/go-overview/)加载现有 JS 迁移和其余 hooks。[入口](main.go)保留现有服务和测试命令使用的目录、自动迁移、监听和 JS 运行池参数。默认关闭自动生成迁移和 hooks 热重载，预热 2 个 JS 运行时。没有打包官方自更新命令或单独的静态站点。

| 运行方式 | 定时信件 | 其他业务 |
|---|---|---|
| 原版 PocketBase 加工作区 hooks | JavaScript | JavaScript |
| 试点程序，环境变量 TWOGETHER_LETTERS 为空或 go | Go | JavaScript |
| 试点程序，TWOGETHER_LETTERS=js | JavaScript | JavaScript |

[信件模块](internal/letters/letters.go)在注册插件之前设置进程内标志。[widget.pb.js](../pb_hooks/widget.pb.js)只在此标志不存在时注册旧的三个接口和每分钟一次的投递任务。[widget.js](../pb_hooks/widget.js)仍供聊天创建钩子校验桌面目标。必须使用配套版本的整个 pb_hooks 和 pb_migrations。只复制试点二进制会丢失其他业务规则。

保持 GET /api/couple/letters、PUT 和 DELETE /api/couple/letters/{id}。列表按发送者与空间过滤。重复预约校验相同 ID、发送者、空间、正文、时间和目标。[投递](internal/letters/delivery.go)每次扫描最多 100 个到期 ID，在事务中复查信件和当前成员空间，用原 ID 新建分享消息并删除队列项。原有集合、索引和客户端均未改动。

## 构建和复现

只在本地或独立构建机执行。从 couple-app/backend/server 启动，使用 Go 1.27、Python 3 和本机 Nginx。竞态检测需要可用的 C 编译器。测试自行创建临时数据库、合成账号和回环端口。未提供 Nginx 时，API 套件会跳过代理测试。

```bash
set -eu
out=$(mktemp -d)
go mod verify
go vet ./...
go test -race ./...
export CGO_ENABLED=0
go build -trimpath -ldflags='-s -w' -o "$out/twogether" .
go build -trimpath -ldflags='-s -w' -o "$out/pocketbase" ganigeorgiev.com/pocketbase/pocketbase/examples/base
export COUPLE_TEST_NGINX=$(command -v nginx)
export GOMEMLIMIT=220MiB
python3 -B ../tests/run.py "$out/pocketbase"
TWOGETHER_LETTERS=go python3 -B ../tests/run.py "$out/twogether"
TWOGETHER_LETTERS=js python3 -B ../tests/run.py "$out/twogether"
TMPDIR=/tmp python3 -B pilot.py "$out/twogether" --delivery
```

[pilot.py](pilot.py) 必须传入试点二进制。去掉 `--delivery` 可只测列表。带此参数时在两次实现切换后分别等待一次真实定时任务。先停前一个进程，再用同一临时库和原令牌启动下一个。测试结束自动清理临时数据。

手工回退时先停止试点程序，保留最新数据，将 TWOGETHER_LETTERS 设为 js 后重启。也可用原版 0.43.0 和本次验证过的 hooks 启动。仅适用于本轮无结构变更的试点。禁止新旧实例同时写同一数据库。
