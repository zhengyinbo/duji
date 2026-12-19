# 度记 · WattLog

度记是一款可以自托管的电表监控应用。它定时读取翼来租里的电表快照，按北京时间统计用电量，并在余量不足、用电过高或采集异常时发送邮件。

**当前版本 1.7.0**　·　单管理员、单电表　·　Java 17　·　Spring Boot 3.5.16　·　H2　·　[Apache-2.0](LICENSE)

[快速开始](#quick-start) · [数据来源](#source) · [配置项](#config) · [Linux 部署](#deploy) · [HTTPS](#https) · [更新与回退](#upgrade) · [备份与恢复](#backup) · [开发与测试](#development) · [排错](#faq)

## 你可以用它做什么

| 页面 | 用途 |
| --- | --- |
| 用电概览 | 查看剩余度数、累计读数、今日用电和估算电费，对比近 7 天或 30 天的用量 |
| 抄表记录 | 分页查看读数，导出全部有效读数为 CSV，核对每日统计时段 |
| 采集日志 | 查看查询时间、平台抄表时间、当次数据、尝试次数与失败原因 |
| 预警历史 | 查看预警产生时间、是否仍在提醒、邮件投递状态 |
| 监控设置 | 设置查询间隔和阈值，连接电表、配置邮箱、测试邮件、修改度记密码 |

度记只查询你有权访问的电表。查询不会触发硬件主动抄表，也没有充值、断电或远程控制功能。平台的登录与房屋接口可能变化。本项目没有提供第三方用户注册、多人共享或多电表切换功能。

<a id="quick-start"></a>
## 1. 本机快速开始

准备 JDK 17、Maven 3.9、Node.js 18 或更高版本、Git 和 Bash。前端是原生 HTML、CSS 和 JavaScript，Node.js 只用于运行测试。Python 3 用于可选的启动检查。推荐在 macOS 或 Linux 上运行，密钥文件依赖 POSIX 文件权限。

```bash
git clone https://github.com/zhengyinbo/duji.git
cd duji
bash package.sh
cp private.properties.example private.properties
chmod 600 private.properties
```

打开 `private.properties`，替换房屋编号、电表序列号和可选的显示名称。下文示例均为虚构值。首次构建需要下载 Maven 依赖。脚本会运行前后端测试，在项目根目录生成 `WattLog.jar` 和 `SHA256SUMS`。

```properties
meter.house-id=10001
meter.id=DEMO001
meter.room=Home
```

**只选一种启动方式**，这两种方式使用不同的数据库目录。

| 启动方式 | 访问地址 | 数据库 |
| --- | --- | --- |
| 在仓库根目录运行 `java -jar WattLog.jar` | [127.0.0.1:18638](http://127.0.0.1:18638/) | `data/wattlog.mv.db` |
| macOS 双击 [启动本地版.command](启动本地版.command) | [127.0.0.1:18646](http://127.0.0.1:18646/) | `local-data/wattlog.mv.db` |

首次打开先创建**度记管理员账号**。账号长 2–36 个字符，密码至少 10 个字符且 UTF-8 编码不超过 72 字节。建议使用独立的长密码。勾选「记住密码」后，浏览器密码管理器负责保存和填充。退出会结束当前网页会话，后台仍继续采集。

在「监控设置」中连接翼来租、配置通知。关闭终端或按 Control+C 会停止本机服务。需要持续监控时可按第 4 节部署到常开的 Linux 服务器。

> 从旧版 Mac 目录迁移时，先停止 1.6.0。若新目录还没有本机数据库，启动脚本会尝试复制并校验同级 `../web-1.6.0/local-data/wattlog.mv.db`。原文件保留，之后两份数据库各自更新。请先配好同一块电表。若原来有账号却出现注册页面，请停止服务并核对目录。

<a id="source"></a>
## 2. 房屋、授权与读数从哪里来

### 数据来源

房屋信息和实时读数来自翼来租。当前版本在启动时先确定要查的房屋和电表，再向平台查询最新数据。下面区分了平台可以提供的信息和度记实际使用的接口。

| 数据 | 来源与处理 |
| --- | --- |
| 房屋编号和电表序列号 | 小程序的用户信息与设备查询能提供这些信息。度记 1.7.0 从私有配置读取这两个查询条件，不会自动枚举账号下的房屋 |
| 房间显示名 | `meter.room` 是可选的自定义标签，不参与房屋校验 |
| 授权 | 用户提交手机号和短信码后，由服务端向 `/mp/user/login` 登录。也可以手动粘贴本人有效 Token |
| 房屋详情和电表 | 服务端查询 `/mp/house/{房屋编号}`，核对返回的房屋 ID，在设备列表按序列号查找唯一电表，并验证所属房屋和设备类型 |
| 读数 | 读取平台返回的抄表时间、累计电量、剩余电量，以及可用的功率、电压、电流和单价 |

如果手头只有小程序，先在个人账号的设备详情里核对表号。平台的 `/mp/user/info` 可返回 `data.sn`，`/mp/device/search` 的设备信息中可包含 `data.house_id` 和 `data.house.name`。这些是观察到的接口字段，平台可能调整。不要把姓名、房号、真实编号、登录响应、短信码或抓包文件发到公开 issue。

### 两次登录分别做什么

1. 登录度记，进入「监控设置 → 翼来租 · 数据接入」。
2. 在翼来租小程序登录页点「获取验证码」。收到短信后直接回度记，不要先在小程序提交同一验证码。
3. 在度记填写 11 位手机号和 6 位验证码，点击「登录翼来租并连接电表」。当前版本不代发短信。验证码只提交一次，服务端对短信登录设置 60 秒间隔。
4. 也可展开「手动填写 Token」，只填授权值，不带请求头名称或空格。已有连接时需要先断开才能更换授权。
5. 检查用电概览中的抄表时间和电表号。成功校验并保存读数后才持久化电表授权。重启会恢复授权，手动断开或确认授权失效会清除它。

「记住手机号」只影响当前浏览器，勾选后才会保存手机号，可点「忘记本机手机号」清除。度记不把验证码存入数据库，也不会把登录响应或 Token 发回页面。其他设备上的翼来租登录状态是否受影响取决于平台。

<a id="config"></a>
## 3. 配置与监控规则

[配置模板](private.properties.example) · [应用默认值](src/main/resources/application.properties) · [数据库结构](src/main/resources/schema.sql)

| 配置项 | 必填 | 作用 |
| --- | --- | --- |
| `meter.house-id` | 是 | 正整数，1–19 位。房屋 ID 与房间显示名不同 |
| `meter.id` | 是 | 电表序列号，1–60 位字母、数字、下划线或连字符。更换电表请使用独立数据库 |
| `meter.room` | 否 | 页面显示标签，可留空。中文可通过环境变量 `METER_ROOM` 传入 |
| `meter.key-file` | 否 | 本机默认 `~/.wattlog/master.key`。容器使用 `/config/wattlog.key` |
| `WATT_DB_PASSWORD` | 否 | H2 连接密码。新建库时确定，已有数据库需继续使用原值。与度记网页登录密码、授权加密密钥相互独立 |
| `spring.datasource.url` | 否 | 默认 `jdbc:h2:file:./data/wattlog`。相对路径以进程工作目录为准 |
| `server.servlet.session.timeout` | 否 | 网页会话默认 12 小时 |

可以用 `METER_HOUSE_ID`、`METER_ID`、`METER_ROOM` 指定对应环境变量。Docker 部署仍需提供挂载的 `private.properties`。服务端私有配置不要加入版本控制。

### 统计与预警

| 设置 | 默认值 | 规则 |
| --- | --- | --- |
| 查询间隔 | 30 分钟 | 允许 1–1440 分钟。手动同步也受 30 秒最短查询间隔限制 |
| 低电量 | 20 度 | 剩余电量小于等于阈值 |
| 日用电 | 15 度 | 统计用电量大于等于阈值 |
| 数据过期 | 3 小时 | 超过阈值仍未收到更新的抄表时间，允许 1–168 小时 |

- **重复读数**。平台抄表时间、累计电量和余量不变时，不重复写入读数表。每次实际查询仍在采集日志留一条记录。同一时间出现冲突、时间回退或累计电量回退时拒绝写入有效读数。
- **每日用电**。按上海时区计算。优先用当日与次日零点后首小时内的首条累计值相减。只有部分时段时标注覆盖情况，缺失日期不做平摊。今日电费按当前电价估算，实际账单以平台为准。
- **失败重试**。查询异常、空响应、解析失败、授权拒绝等情况约 30 秒后重试，最多两次。三次失败后生成预警。最后一次仍为授权错误时清除 Token 并暂停。普通网络故障按设置周期继续。第一次连接最终失败会清除本次临时授权。
- **邮件通知**。在「监控设置」开启邮件预警，填写收件人、发件人、SMTP 授权码，保存并发测试邮件。网页配置支持 QQ、Foxmail、163、126、Gmail 的 SMTP 服务，使用 TLS 端口 465。发件邮箱不变时留空沿用原授权。关闭并保存会删除邮箱配置和已保存的 SMTP 授权码。
- **去重**。同类持续故障不会反复新建预警。邮件投递失败会再尝试一次。未配置邮件仍可查看站内预警。

<a id="deploy"></a>
## 4. 在 Linux 服务器首次部署

以下示例适用于一台全新的 Linux 主机。使用 Docker Engine、Compose v2 和同机 Nginx，构建在开发机完成。已有 `/opt/wattlog/current` 的实例请直接看[升级说明](#upgrade)。不要在已有实例上初始化新数据库或覆盖密钥。

```text
浏览器 ── HTTPS 18639 ──> Nginx ── HTTP 127.0.0.1:18638 ──> 度记
                                                          ├─ H2 数据文件
                                                          ├─ 翼来租 HTTPS 443
                                                          └─ SMTP TLS 465
```

| 位置 | 作用 |
| --- | --- |
| `/opt/wattlog/config/private.properties` | 服务器独立配置 |
| `/opt/wattlog/config/wattlog.key` | 32 字节的授权加密密钥 |
| `/opt/wattlog/data/wattlog.mv.db` | H2 文件，保存账号、读数、预警、设置和密文 |
| `/opt/wattlog/releases/web-*` | 每次部署的独立目录 |
| `/opt/wattlog/current` | 指向当前生效版本的软链接 |
| `/opt/wattlog/backups/` | 升级前和手动创建的离线备份 |

### 4.1 检查主机并准备发布包

服务器需要 Bash、Docker、`docker compose`、`curl`、`ss`、`flock`、`sha256sum` 和常用 GNU 命令。容器按 UID/GID 10001 运行。Compose 使用 [host 网络](https://docs.docker.com/engine/network/drivers/host/)，Java 进程只绑定服务器回环地址。不要额外映射 18638 到公网。

在服务器上先检查 Docker 及端口占用。若已有同名容器、目录或端口占用，先查清来源。

```bash
sudo docker version
sudo docker compose version
sudo ss -ltnp 'sport = :18638 or sport = :18639'
sudo docker ps -a --filter label=com.docker.compose.project=wattlog
```

在**开发机**仓库根目录构建。将示例 SSH 主机换成自己的服务器，首次连接时先核对主机指纹。

```bash
bash package.sh
python3 smoke.py
export DUJI_SSH_TARGET=deploy@your-host
tar -cf duji-release.tar Dockerfile .dockerignore compose.yaml WattLog.jar install.sh SHA256SUMS
scp duji-release.tar private.properties.example backup.sh deploy/nginx.conf.example "$DUJI_SSH_TARGET:"
ssh "$DUJI_SSH_TARGET"
```

### 4.2 设置服务器私有配置

下面的命令在**服务器**执行，假设上传文件位于当前用户主目录。先核对 `/opt/wattlog` 未被使用。仅在全新安装时执行。以下步骤在同一个 Bash 会话中完成。

```bash
set -eu
base=/opt/wattlog
if sudo test -e "$base"; then echo '目录已存在，请核对实例'; exit 1; fi
sudo install -d -m 700 "$base" "$base/releases" "$base/backups"
sudo install -d -o 10001 -g 10001 -m 700 "$base/config" "$base/data"
release=$(sudo mktemp -d "$base/releases/web-XXXXXXXX")
sudo tar --no-same-owner -xf "$HOME/duji-release.tar" -C "$release"
sudo install -m 700 "$HOME/backup.sh" "$base/backup.sh"
sudo install -o 10001 -g 10001 -m 600 "$HOME/private.properties.example" "$base/config/private.properties"
sudoedit "$base/config/private.properties"
```

在编辑器里设置真实的 `meter.house-id` 和 `meter.id`。不要在命令行、仓库或终端截图里粘贴真实授权。新建服务器密钥，已有密钥禁止覆盖。

```bash
sudo bash -c 'set -euC
umask 077
key=/opt/wattlog/config/wattlog.key
head -c 32 /dev/urandom > "$key"
chown 10001:10001 "$key"
chmod 600 "$key"'
sudo bash -c 'cd "$1" && sha256sum -c SHA256SUMS && docker compose config --quiet && docker compose build web' _ "$release"
```

### 4.3 先通过 SSH 隧道创建管理员

首次运行 [install.sh](install.sh) 需要一份已创建管理员的离线种子库。使用临时容器创建它，先不要开放公网入口。在刚才的**服务器终端**运行下面的命令并保持前台运行。

```bash
set +e
sudo bash -c 'cd "$1" && exec docker compose run --rm --no-deps web --spring.datasource.url=jdbc:h2:file:/app/data/bootstrap' _ "$release"
```

在**开发机另开终端**，建立本机到服务器回环端口的隧道。

```bash
ssh -o ExitOnForwardFailure=yes -N -L 127.0.0.1:18648:127.0.0.1:18638 deploy@your-host
```

浏览器打开 [本机隧道入口](http://127.0.0.1:18648/)，创建管理员并确认能登录。此时不用连接电表或填写邮件授权。先关掉开发机隧道，再回到服务器终端按 Control+C，等待临时容器完全退出。

### 4.4 安装并在服务器验收

确认 18638 已释放，且 `release` 仍指向本次发布目录。重连 SSH 后需要手动恢复 `base`、`release` 变量，可用 `sudo ls -ld /opt/wattlog/releases/web-*` 查看目录。

```bash
set -eu
sudo test -s "$base/data/bootstrap.mv.db"
sudo test ! -e "$base/data/wattlog.mv.db"
sudo mv "$base/data/bootstrap.mv.db" "$release/seed.mv.db"
sudo bash "$release/install.sh"
curl -fsS http://127.0.0.1:18638/healthz
curl -fsS http://127.0.0.1:18638/api/session | grep -q '"setup":false'
curl -sS -o /dev/null -w '%{http_code}\n' http://127.0.0.1:18638/api/view
sudo bash -c 'cd /opt/wattlog/current && docker compose ps'
```

预期看到 `DEPLOY_OK`、健康检查 `wattlog-1.7.0`，未登录访问 `/api/view` 返回 401。种子库包含账号密码哈希，仅限管理员访问。可在验收后将种子库移入受保护的离线备份目录。

<a id="https"></a>
## 5. 配置 HTTPS 与公网访问

只需个人访问时，可以继续使用 SSH 隧道。需要多设备直接访问时，给服务器配置域名、匹配该域名的 TLS 证书和自动续期，再配置 Nginx。示例采用 `https://meter.example.org:18639`。使用 IP 访问需要证书包含该 IP，不能用域名证书代替。

1. 在同一台 Linux 主机安装 Nginx，确认支持 [proxy_cookie_flags](https://nginx.org/en/docs/http/ngx_http_proxy_module.html#proxy_cookie_flags) 和 [请求限速](https://nginx.org/en/docs/http/ngx_http_limit_req_module.html)。示例文件需从 `http` 上下文加载。
2. 复制 [Nginx 示例](deploy/nginx.conf.example)，替换所有域名、证书路径、监听端口与完整的 POST Origin。使用默认 443 端口时，Origin 通常不含 `:443`。
3. 保留示例中的路由白名单、登录限速、Host 校验和对 `/api/setup` 的封禁。代理只向同机回环地址转发，设置上游 Host 为 localhost 并清除客户端传入的转发头。不要把前端用户提供的请求头直接用作本机信任依据。
4. 检查配置通过后重新加载。云安全组、轻量实例防火墙和系统防火墙只需为该服务放行 HTTPS 监听端口 TCP 18639，可按需限制来源。请保持 18638 仅本机可达。

```bash
sudo install -m 644 "$HOME/nginx.conf.example" /etc/nginx/conf.d/duji.conf
sudoedit /etc/nginx/conf.d/duji.conf
sudo nginx -t && sudo systemctl reload nginx
```

从服务器外的网络检查公网地址。不要跳过证书验证。

```bash
url=https://meter.example.org:18639
curl -fsS "$url/healthz"
curl -sS -o /dev/null -w '%{http_code}\n' "$url/api/view"
curl -sS -o /dev/null -w '%{http_code}\n' "$url/api/setup"
```

预期依次为版本标识、401、403。最后用浏览器登录，验证保存设置、分页、导出、电表查询和测试邮件。若 POST 返回 403，优先检查公网站点的协议、域名、端口是否与 Origin 配置一致。

<a id="upgrade"></a>
## 6. 更新已有实例与回退

### 升级前

- 确认 `/opt/wattlog/current` 是指向 `/opt/wattlog/releases/web-*` 的软链接。升级脚本针对本项目的托管目录结构，不能直接接管其他 Compose 项目。
- 从旧的固定电表版本更新时，先在服务器的 `/opt/wattlog/config/private.properties` 补齐原房屋编号和原电表序列号。保留原有数据库配置。确认文件归属 `10001:10001` 且权限为 `600`。
- 1.6 及更早版本没有持久化网页授权，首次升级需要重新连接电表并填写 SMTP 授权码。已使用加密存储的实例必须保留原密钥。
- 升级会短暂停服。在维护窗口先做备份，记录原版本目录、证书和配置位置。确认 SSH 密钥、已验证的 known_hosts 与服务器端 `sudo -n` 权限可用。

### 在开发机发布

```bash
git pull --ff-only
bash package.sh
python3 smoke.py
export DUJI_SSH_TARGET=deploy@your-host
export DUJI_PUBLIC_URL=https://meter.example.org:18639
bash Upgrade.command
```

[Upgrade.command](Upgrade.command) 校验本机摘要，用 SSH 传输 Dockerfile、构建忽略规则、Compose 文件、JAR、安装脚本及摘要。它不会上传本机数据库、配置或授权密钥。远端先构建镜像，再停旧服务、复制并校验离线数据库、启动新版本、检查监听地址与登录保护，最后切换软链接。安装脚本在切换期间出现错误会尝试恢复旧库及旧容器。

**公网验收失败不代表服务器已经回退。** 外部 HTTPS 检查在安装完成之后执行。遇到失败先查看 `current` 指向、回环健康检查、容器日志和 Nginx，再决定是否回退。切勿连续重复部署来排查网络故障。

<a id="backup"></a>
## 7. 备份、恢复和密钥

| 数据 | 保存与恢复 |
| --- | --- |
| 管理员密码 | BCrypt 哈希。丢失后没有邮件重置入口，请保管好管理员凭据 |
| 电表 Token、SMTP 授权码 | 数据库保存 AES-256-GCM 密文，按账号、授权用途和表号或发件邮箱校验。应用运行时需要解密 |
| 主密钥 | 32 字节文件。数据库与密钥应分开备份，密钥只允许所有者访问 |
| 读数、预警和日志 | 保存在 H2，不自动清理。查询历史每页最多 100 条。旧版本未记录的失败或重复查询无法追溯 |
| CSV | 包含全部有效读数，不包含账号、授权、预警与完整采集日志，不能用于整库恢复 |

### 手动备份

在服务器运行 [backup.sh](backup.sh)。脚本取得部署锁，停止容器，复制整个数据目录，校验数据库文件并尝试重启。备份会产生短暂停服。另行备份私有配置、匹配的密钥和当前版本路径，做好访问限制和异机保管。

```bash
sudo bash /opt/wattlog/backup.sh
sudo readlink -f /opt/wattlog/current
sudo ls -ld /opt/wattlog/backups/*
curl -fsS http://127.0.0.1:18638/healthz
```

本机使用时先按 Control+C 停止服务，备份实际使用的 `data/` 或 `local-data/`，以及独立保管的 `~/.wattlog/master.key`。不要直接复制运行中的 H2 文件，也不要将密钥与数据一起放进公开仓库。

### 恢复或回退

1. 暂停发布、定时备份和公网流量，确认目标备份的时间、原版本目录、原镜像和密钥。升级备份目录名对应**发起升级的新发布目录**，其中保存的是升级前数据库。
2. 先停止当前服务，完整保留故障现场。恢复会使数据库回到备份时间点，之后的记录需另行核对。
3. 选择和备份结构兼容的发布目录，保持文件归属与配置一致。下面示例由服务器管理员在 root Bash 中执行，先替换两个路径。若只恢复同版数据库，`target` 使用当前版本实际路径。
4. 启动后验证健康状态、账号、历史条数、最近抄表时间、邮件和电表授权，再恢复入口。曾清除的授权可能仍在旧备份中，恢复后请重新检查。

```bash
set -eu
cd /opt/wattlog
target=/opt/wattlog/releases/web-REPLACE
snapshot=/opt/wattlog/backups/manual-REPLACE
test -s "$target/compose.yaml"
test -s "$snapshot/wattlog.mv.db"
test -s config/wattlog.key
exec 9>install.lock
flock -n 9
saved="data.before-restore-$(date -u +%Y%m%dT%H%M%SZ)"
test ! -e "$saved"
(cd current && docker compose -p wattlog down)
mv data "$saved"
cp -a "$snapshot" data
cmp "$snapshot/wattlog.mv.db" data/wattlog.mv.db
(cd "$target" && docker compose -p wattlog up -d --no-build)
(cd "$target" && docker compose -p wattlog ps)
curl --retry 12 --retry-delay 3 --retry-connrefused -fsS http://127.0.0.1:18638/healthz
ln -s "$target" "link-$$"
mv -Tf "link-$$" current
flock -u 9
```

如检查失败，先保留旧数据目录和日志，停止刚启动的容器，再按记录恢复之前的版本和目录。不要新建密钥尝试解密已有授权。

<a id="development"></a>
## 8. 开发与测试

| 文件 | 负责的功能 |
| --- | --- |
| [WattLog.java](src/main/java/cn/wattlog/WattLog.java) | 启动、管理员初始化、登录、会话、密码和健康检查 |
| [MeterSource.java](src/main/java/cn/wattlog/MeterSource.java) | 翼来租登录、固定域名的房屋查询、身份与数据校验 |
| [Monitor.java](src/main/java/cn/wattlog/Monitor.java) | 定时任务、去重、统计、重试、预警、历史与 CSV |
| [CredentialStore.java](src/main/java/cn/wattlog/CredentialStore.java) | 密钥文件、授权加密和读取 |
| [Notice.java](src/main/java/cn/wattlog/Notice.java) | 邮箱校验和 SMTP 客户端 |
| [static](src/main/resources/static) | 移动端与桌面共用页面、图表、交互 |
| [schema.sql](src/main/resources/schema.sql) | H2 表和增量字段 |
| [测试目录](src/test) | 模拟平台响应、登录和数据库行为 |
| [compose.yaml](compose.yaml) · [Dockerfile](Dockerfile) | 单实例容器和健康检查 |

```bash
node frontend-test.cjs
mvn test
bash package.sh
python3 smoke.py
docker compose config --quiet
```

- `package.sh` 运行 Node 检查和 Maven 的 package 生命周期，再生成发布摘要。仅在依赖已缓存时可用 `bash package.sh -o`。产物和摘要由本机构建生成，不提交 Git。
- `smoke.py` 使用 127.0.0.1:18645、内存数据库和临时密钥，检查管理员流程、无效验证码输入、配置、分页和响应脱敏。运行前确保端口空闲。
- macOS 如有兼容的旧版 JAR，可运行 `python3 migration-test.py /path/to/1.6.0/WattLog.jar`。它使用临时目录和端口演练迁移、保留原库、重启恢复及清除邮箱授权。旧版 JAR 不随仓库分发。
- 平台登录和采集单元测试使用模拟响应，不能替代真实账号的授权验证。Compose 配置检查也不能替代在目标主机上的镜像构建、TLS 和外网验收。

### 内部接口与数据模型

页面与后端同源。除静态资源、会话状态、健康检查和初始化登录流程外，业务请求需要已登录会话。写请求受 CSRF 保护。不要把 Token、短信码或授权码放进 URL。

| 请求 | 作用 |
| --- | --- |
| `GET /healthz` | 检查数据库连接并返回应用版本 |
| `GET /api/session` | 当前会话、初始化状态和 CSRF 信息 |
| `GET /api/view` | 概览、阈值和最近读数 |
| `GET /api/view?history=polls` | 按游标查看历史，可选 `samples`、`polls`、`alerts`。后续页传 `before`，读数用上页末条时间戳，其他记录用 ID |
| `GET /api/export` | 导出有效读数 CSV |
| `POST /api/connect`、`/api/disconnect`、`/api/sync` | 连接、清除电表授权、手动查询 |
| `POST /api/prefs`、`/api/notice`、`/api/test-mail` | 修改阈值、邮箱设置、发送测试邮件 |

`owner` 保存管理员，`prefs` 保存监控设置，`samples` 保存去重读数，`polls` 保存每次采集，`events` 保存预警和投递状态，`credentials` 保存授权密文。当前仅支持 ID 为 1 的管理员。将来扩展多用户还需要按登录身份选择上下文，调整单行约束与读数主键，独立调度每个用户的采集任务并验证数据隔离。

<a id="faq"></a>
## 9. 常见问题

| 现象 | 优先检查 |
| --- | --- |
| 启动时提示房屋或电表配置无效 | 检查工作目录、模板占位符、挂载路径、UID 10001 的读权限，核对 ID 与序列号 |
| 启动时提示为不同电表使用独立数据库 | 当前表号与旧库绑定不符。恢复原配置或为新电表使用新目录 |
| 缺少密钥或授权校验失败 | 检查密钥路径、长度、权限及其与数据库的配对关系。不要删除数据库 |
| 本机能访问，公网超时 | 先看回环健康检查，再检查 Nginx 是否监听正确端口、云防火墙、入站来源与 DNS |
| 网页可开，保存返回 403 | 检查会话和 CSRF，确认 Origin 与外部访问地址一致，并检查上游 Host 及转发头配置 |
| 收到验证码却登录失败 | 检查验证码是否已使用或过期，等待限流结束。可用本人有效 Token 手动连接 |
| 查询成功但历史读数数量不增加 | 比较采集日志的查询时间和平台抄表时间，平台尚未更新时只新增采集记录 |
| 图表显示部分时段 | 检查每日零点附近是否有数据以及主机时间，避免把缺失时段当作用电量为零 |
| 邮件未收到 | 检查授权码、SMTP 开通状态、出站 465、收件地址和垃圾邮件，查看预警投递状态 |
| 升级后出现 502 | 检查下方日志、配置文件、密钥权限与健康检查。确认当前软链接后再决定是否回退 |

```bash
sudo bash -c 'cd /opt/wattlog/current && docker compose ps && docker compose logs --tail 80 web'
sudo nginx -t
sudo ss -ltnp 'sport = :18638 or sport = :18639'
```

提交问题时可附版本、复现步骤、脱敏错误和部署方式。请移除账号、真实地址、表号、Cookie、授权信息、数据库及密钥。

## 许可证

项目采用 [Apache License 2.0](LICENSE)。使用第三方服务时，请确保拥有相应账号和设备的访问权限。
