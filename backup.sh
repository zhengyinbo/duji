#!/usr/bin/env bash
set -euo pipefail
umask 077
cd /opt/wattlog
exec 9>install.lock
flock -n 9 || { echo "部署或备份进行中"; exit 1; }
test -L current
test -s data/wattlog.mv.db
dest="$PWD/backups/manual-$(date -u +%Y%m%dT%H%M%SZ)"
test ! -e "$dest"
cd current
docker compose -p wattlog stop web
trap 'docker compose -p wattlog start web' EXIT
cp -a /opt/wattlog/data "$dest.partial"
cmp /opt/wattlog/data/wattlog.mv.db "$dest.partial/wattlog.mv.db"
mv "$dest.partial" "$dest"
printf 'BACKUP_OK %s\n' "$dest"
