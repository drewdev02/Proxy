#!/usr/bin/env bash
# Genera los iconos de la app a partir de assets/icon/proxyuci.svg (con placa y sombra, como los de macOS) y de
# assets/icon/proxyuci-full.svg (a sangre, para iOS):
#   assets/icon/ProxyUCI.icns              el del paquete de macOS (tools/macos-dmg/build-dmg.sh)
#   assets/icon/ProxyUCI.ico               el del .exe de Windows (tools/windows-exe/build-exe.ps1)
#   desktopApp/resources/proxyuci-icon.png el de la ventana en Windows y el del Dock sin empaquetar (./kotlin run)
#   iosApp/.../AppIcon.appiconset/app-icon-1024.png  el de iOS, opaco como exige el App Store
# El de Android no sale de aquí: son vectores (androidApp/res/drawable/ic_launcher_*.xml) con el mismo dibujo.
#
# Uso: tools/icons/build-icons.sh
# Requisitos: macOS (sips dibuja el SVG; iconutil arma el .icns) y python3. Lo generado se guarda en el repositorio,
# así que solo hace falta volver a ejecutarlo al cambiar los SVG.
set -euo pipefail

REPO="$(cd "$(dirname "$0")/../.." && pwd)"
SVG="$REPO/assets/icon/proxyuci.svg"
SVG_FULL="$REPO/assets/icon/proxyuci-full.svg"
IOS_ICON="$REPO/iosApp/src/Assets.xcassets/AppIcon.appiconset/app-icon-1024.png"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

for tool in sips iconutil python3; do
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

# 3. El de la ventana y el del Dock en desarrollo: 512 px bastan y el jar no crece de más.
sips -z 512 512 "$WORK/1024.png" --out "$REPO/desktopApp/resources/proxyuci-icon.png" >/dev/null

# 4. Windows: sus iconos llenan más el cuadro que los de macOS, así que se recorta el margen (la placa y su sombra
#    quedan dentro). El .ico guarda cada tamaño como PNG, lo que Windows admite desde Vista.
sips -c 880 880 "$WORK/1024.png" --out "$WORK/windows.png" >/dev/null
ICO_SIZES=(16 24 32 48 64 128 256)
for size in "${ICO_SIZES[@]}"; do
  sips -z "$size" "$size" "$WORK/windows.png" --out "$WORK/ico-$size.png" >/dev/null
done
python3 - "$REPO/assets/icon/ProxyUCI.ico" "${ICO_SIZES[@]/#/$WORK/ico-}" <<'PYTHON'
import struct, sys
out, pngs = sys.argv[1], [p + ".png" for p in sys.argv[2:]]
images = [open(p, "rb").read() for p in pngs]
sizes = [int(p.rsplit("-", 1)[1][:-4]) for p in pngs]
offset = 6 + 16 * len(images)
data = struct.pack("<HHH", 0, 1, len(images))
for size, image in zip(sizes, images):
    side = 0 if size >= 256 else size  # 0 quiere decir 256
    data += struct.pack("<BBBBHHII", side, side, 0, 0, 1, 32, len(image), offset)
    offset += len(image)
open(out, "wb").write(data + b"".join(images))
PYTHON

# 5. iOS: a sangre (el sistema pone las esquinas) y sin canal alfa, que el App Store rechaza. sips no sabe quitarlo
#    directamente: pasar por JPEG a la máxima calidad lo quita.
sips -s format png "$SVG_FULL" --out "$WORK/ios.png" >/dev/null
sips -s format jpeg -s formatOptions best "$WORK/ios.png" --out "$WORK/ios.jpg" >/dev/null
sips -s format png "$WORK/ios.jpg" --out "$IOS_ICON" >/dev/null

echo "Iconos generados:"
ls -l "$REPO/assets/icon/ProxyUCI.icns" "$REPO/assets/icon/ProxyUCI.ico" \
  "$REPO/desktopApp/resources/proxyuci-icon.png" "$IOS_ICON"
