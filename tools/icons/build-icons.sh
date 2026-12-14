#!/usr/bin/env bash
# Genera los iconos de la app a partir de assets/icon/proxyuci.svg:
#   assets/icon/ProxyUCI.icns              el del paquete de macOS (tools/macos-dmg/build-dmg.sh)
#   desktopApp/resources/proxyuci-icon.png el del Dock al ejecutar sin empaquetar (./kotlin run)
#
# Uso: tools/icons/build-icons.sh
# Requisitos: macOS (sips dibuja el SVG; iconutil arma el .icns). Lo generado se guarda en el repositorio, así que solo
# hace falta volver a ejecutarlo al cambiar el SVG.
set -euo pipefail

REPO="$(cd "$(dirname "$0")/../.." && pwd)"
SVG="$REPO/assets/icon/proxyuci.svg"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

for tool in sips iconutil; do
  command -v "$tool" >/dev/null || { echo "Falta $tool: este script solo funciona en macOS" >&2; exit 1; }
done

# 1. El SVG a 1024 px; los tamaños menores se reducen desde ahí.
sips -s format png "$SVG" --out "$WORK/1024.png" >/dev/null
[[ "$(sips -g pixelWidth "$WORK/1024.png" | awk '/pixelWidth/ {print $2}')" == "1024" ]] \
  || { echo "sips no dibujó el SVG a 1024 px" >&2; exit 1; }

# 2. El .icns: cada tamaño a 1x y a 2x, con los nombres que espera iconutil.
ICONSET="$WORK/ProxyUCI.iconset"
mkdir -p "$ICONSET"
for size in 16 32 128 256 512; do
  sips -z "$size" "$size" "$WORK/1024.png" --out "$ICONSET/icon_${size}x${size}.png" >/dev/null
  double=$((size * 2))
  sips -z "$double" "$double" "$WORK/1024.png" --out "$ICONSET/icon_${size}x${size}@2x.png" >/dev/null
done
iconutil -c icns "$ICONSET" -o "$REPO/assets/icon/ProxyUCI.icns"

# 3. El del Dock en desarrollo: 512 px bastan y el jar no crece de más.
sips -z 512 512 "$WORK/1024.png" --out "$REPO/desktopApp/resources/proxyuci-icon.png" >/dev/null

echo "Iconos generados:"
ls -l "$REPO/assets/icon/ProxyUCI.icns" "$REPO/desktopApp/resources/proxyuci-icon.png"
