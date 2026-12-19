#!/bin/bash
set -eu
umask 077
cd "$(dirname "$0")"
url=http://127.0.0.1:18646
old="../web-1.6.0/local-data/wattlog.mv.db"
db="local-data/wattlog.mv.db"
if /usr/sbin/lsof -nP -iTCP:18646 -sTCP:LISTEN >/dev/null 2>&1; then
  echo "本机端口 18646 已在使用，请在旧版终端按 Control+C 停止后再启动。"
  exit 1
fi
if [[ ! -e "$db" && -s "$old" ]]; then
  if /usr/sbin/lsof -t "$old" >/dev/null 2>&1; then
    echo "旧数据库正在使用，请先停止旧版本。"
    exit 1
  fi
  mkdir -p local-data
  copy=$(mktemp local-data/import.XXXXXXXX)
  trap 'unlink "$copy"' EXIT
  cp "$old" "$copy"
  cmp "$old" "$copy"
  if /usr/sbin/lsof -t "$old" >/dev/null 2>&1; then exit 1; fi
  ln "$copy" "$db"
  unlink "$copy"
  trap - EXIT
  echo "已复制 1.6.0 的账号和历史数据，旧数据库保持原样。"
fi
echo "正在启动度记本地版。按 Control+C 停止。"
java -jar WattLog.jar --server.address=127.0.0.1 --server.port=18646 \
  --spring.datasource.url=jdbc:h2:file:./local-data/wattlog &
pid=$!
stop_local_wattlog() {
  kill "$pid" 2>/dev/null || true
  wait "$pid" 2>/dev/null || true
}
trap stop_local_wattlog EXIT
trap 'exit 0' INT TERM HUP
for attempt in {1..60}; do
  if ! kill -0 "$pid" 2>/dev/null; then
    echo "启动失败，请检查 Java 版本或端口占用。"
    exit 1
  fi
  if /usr/sbin/lsof -nP -a -p "$pid" -iTCP:18646 -sTCP:LISTEN >/dev/null 2>&1 &&
     [[ "$(curl --noproxy '*' --max-time 2 -fs "$url/healthz" || true)" == wattlog-1.7.0 ]]; then
    echo "度记本地版已启动 $url"
    if [[ "${1:-}" != "--no-browser" ]]; then open "$url/" || true; fi
    wait "$pid"
    trap - EXIT
    exit 0
  fi
  sleep 0.5
done
echo "本地服务未能按时启动。"
exit 1
