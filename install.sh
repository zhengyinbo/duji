#!/usr/bin/env bash
set -Eeuo pipefail
umask 077
cd "$(dirname "$0")"
dir=$PWD
base=/opt/wattlog
[[ -s "$base/config/private.properties" ]] || { echo "请先配置 $base/config/private.properties"; exit 1; }
[[ $(id -u) == 0 && $(uname) == Linux && $dir == "$base"/releases/web-* ]]
for tool in docker ss curl sha256sum flock; do command -v "$tool" >/dev/null || { echo "缺少 $tool"; exit 1; }; done
exec 9>"$base/install.lock"
flock -n 9 || { echo '已有部署在执行'; exit 1; }
docker compose version
docker info --format 'Docker {{.ServerVersion}} / {{.Architecture}}'
sha256sum -c SHA256SUMS
release="1.7.0-$(sha256sum WattLog.jar | cut -c1-12)"
printf 'WATT_RELEASE=%s\n' "$release" > .env
dc(){ docker compose -p wattlog "$@"; }
dc config --quiet
prev=$(readlink -f "$base/current" || true)
old=false
if [[ -L "$base/current" && "$prev" == "$base"/releases/web-* && -f "$prev/compose.yaml" ]]; then
    old=true
elif [[ -e "$base/current" || -L "$base/current" || -e "$base/data/wattlog.mv.db" || -n "$(docker ps -aq --filter label=com.docker.compose.project=wattlog)" ]]; then
    echo '检测到未托管的同名服务或数据库，保持原状'; exit 1
fi
if [[ -n "$(ss -H -ltn 'sport = :18638')" ]]; then
    if ! $old || [[ "$(curl -fsS --max-time 4 http://127.0.0.1:18638/healthz || true)" != wattlog-* ]]; then
        echo '18638 已被占用，未修改任何服务'; exit 1
    fi
fi
if $old && [[ ! -s "$base/data/wattlog.mv.db" ]]; then echo '原数据库缺失，已中止'; exit 1; fi
if ! $old && [[ ! -s seed.mv.db ]]; then echo '首次部署需要已停服的数据库副本'; exit 1; fi
if $old && [[ -e seed.mv.db ]]; then echo '服务器已存在，拒绝覆盖'; exit 1; fi
echo '正在构建镜像，尚未停止原服务'
dc build
docker run --rm --network none --entrypoint /bin/bash "wattlog:$release" -ec 'command -v grep && java -version'
install -d -m 700 "$base/backups"
install -d -m 700 -o 10001 -g 10001 "$base/data" "$base/config"
key="$base/config/wattlog.key"
if [[ ! -e "$key" ]]; then
    if $old && grep -q METER_KEY_FILE "$prev/compose.yaml"; then
        echo "缺少度记密钥，请恢复原密钥后再更新"; exit 1
    fi
    (set -C; head -c 32 /dev/urandom > "$key")
    chown 10001:10001 "$key"
    chmod 600 "$key"
fi
[[ -f "$key" && ! -L "$key" && $(wc -c < "$key") -eq 32 ]]
backup="$base/backups/$(basename "$dir")"
revert(){
    rc=$?
    trap - ERR
    set +e
    echo '发布失败，停止本次容器并回退'
    dc logs --tail 12 web
    dc down || exit "$rc"
    if $old; then
        if [[ -s "$backup/wattlog.mv.db" ]]; then
            mv "$base/data" "$dir/failed-data" && cp -a "$backup" "$base/data" || exit "$rc"
        fi
        (cd "$prev"; dc up -d --no-build)
    elif [[ -d "$base/data" ]]; then
        mv "$base/data" "$dir/failed-data"
    fi
    exit "$rc"
}
if $old; then
    (cd "$prev"; dc stop web)
    trap revert ERR
    cp -a "$base/data" "$backup.partial"
    cmp "$base/data/wattlog.mv.db" "$backup.partial/wattlog.mv.db"
    mv "$backup.partial" "$backup"
else
    trap revert ERR
    install -m 600 -o 10001 -g 10001 seed.mv.db "$base/data/wattlog.mv.db"
    cmp seed.mv.db "$base/data/wattlog.mv.db"
fi
dc up -d --no-build
ready=false
for i in {1..60}; do
    if [[ "$(curl -fsS --max-time 2 http://127.0.0.1:18638/healthz 2>/dev/null || true)" == 'wattlog-1.7.0' ]]; then ready=true; break; fi
    sleep 2
done
$ready
listen=$(ss -H -ltn 'sport = :18638' | awk '{print $4}')
[[ "$listen" == 127.0.0.1:18638 || "$listen" == '[::ffff:127.0.0.1]:18638' ]] || false
[[ "$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:18638/api/view)" == 401 ]] || false
curl -fsS http://127.0.0.1:18638/api/session | grep -q '"setup":false'
docker inspect --format '{{.State.Running}}' "$(dc ps -q web)" | grep -qx true
ln -s "$dir" "$dir/link"
mv -Tf "$dir/link" "$base/current"
trap - ERR
dc ps
echo "DEPLOY_OK $release loopback=127.0.0.1:18638 auth=401 existing_account=yes"
