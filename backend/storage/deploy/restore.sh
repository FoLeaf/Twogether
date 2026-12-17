#!/bin/bash
# Restore a verified bundle to a new Linux host. Do not activate or overwrite a live store.
set -euo pipefail
umask 077
test "$(id -u)" = 0
here=$(cd "$(dirname "$0")" && pwd)
src=$(realpath -e "${1:?provide decrypted snapshot directory}")
python3 "$here/snapshot.py" verify "$src"
app=/srv/twogether-storage
cfg=/etc/twogether-storage
data=/var/lib/twogether-storage
unit=/etc/systemd/system/twogether-storage.service
for target in "$app" "$cfg" "$data" "$unit"; do
    if [ -e "$target" ] || [ -L "$target" ]; then
        echo "Destination already exists: $target" >&2
        exit 1
    fi
done
if ! id twogether-storage >/dev/null 2>&1; then
    useradd --system --home-dir "$data" --no-create-home --shell /usr/sbin/nologin twogether-storage
fi
hash=$(sha256sum "$src/release/twogether-storage" | cut -c1-16)
install -d -m755 "$app" "$app/releases" "$app/releases/$hash"
install -m755 "$src/release/twogether-storage" "$app/releases/$hash/twogether-storage"
ln -s "$app/releases/$hash" "$app/current"
install -m700 "$here/snapshot.py" "$app/snapshot.py"
install -d -m700 "$cfg"
install -m600 "$src/config/storage.env" "$src/config/wrap.key" "$cfg/"
owner=(-o twogether-storage -g twogether-storage)
install -d -m700 "${owner[@]}" "$data" "$data/auth" "$data/index"
install -m600 "${owner[@]}" "$src/index/catalog.db" "$data/index/"
if [ -f "$src/auth/drive.json" ]; then
    install -m600 "${owner[@]}" "$src/auth/drive.json" "$data/auth/"
fi
install -m644 "$src/release/twogether-storage.service" "$unit"
systemd-analyze verify "$unit"
systemctl daemon-reload
echo "Files restored. Stop the old writer before starting twogether-storage.service."
