#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
export COPYFILE_DISABLE=1
host=${DUJI_SSH_TARGET:?请设置 DUJI_SSH_TARGET，例如 deploy@your-host}
url=${DUJI_PUBLIC_URL:?请设置 DUJI_PUBLIC_URL，例如 https://meter.example.org:18639}
url=${url%/}
[[ "$host" != -* && "$url" == https://* ]] || exit 1
shasum -a 256 -c SHA256SUMS
tar -cf - Dockerfile .dockerignore compose.yaml WattLog.jar install.sh SHA256SUMS |
  ssh -o BatchMode=yes -o ConnectTimeout=15 -o StrictHostKeyChecking=yes -o ServerAliveInterval=20 "$host" '
    set -eu
    sudo -n test -L /opt/wattlog/current
    sudo -n test -s /opt/wattlog/data/wattlog.mv.db
    target=$(sudo -n mktemp -d /opt/wattlog/releases/web-XXXXXXXX)
    sudo -n tar --no-same-owner -xf - -C "$target"
    sudo -n bash "$target/install.sh"
  '
test "$(curl --noproxy "*" -fsS --max-time 10 "$url/healthz")" = wattlog-1.7.0
test "$(curl --noproxy "*" -sS --max-time 10 -o /dev/null -w "%{http_code}" "$url/api/view")" = 401
echo "HTTPS_OK $url"
