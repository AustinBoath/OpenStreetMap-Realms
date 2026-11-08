#!/bin/sh
# Builds the Windows distribution: dist/OpenStreetMap-Realms-1.3.0.zip
# Needs: JDK 21, Go, mingw windres (for the exe's version info), npm, python3, a Windows x64 Temurin 21 JRE zip.
set -e
cd "$(dirname "$0")/.."
VER=1.3.0
H2=${H2_JAR:-/usr/share/java/h2.jar}
JRE_ZIP=${WINDOWS_JRE_ZIP:-/tmp/dl/jre.zip}
D=dist/OpenStreetMap-Realms
rm -rf out-main dist; mkdir -p out-main "$D/lib" "$D/runtime"
javac --release 21 -Xlint:-options -d out-main -cp "$H2" src/realms/*.java
jar --create --file "$D/lib/realms-$VER.jar" --main-class realms.Main -C out-main .
cp "$(readlink -f $H2)" "$D/lib/h2.jar"
python3 build/prepare_web.py
cp -r web "$D/web"
python3 build/prepare_earth.py
mkdir -p "$D/data" && cp -r data/earth "$D/data/earth"
unzip -q "$JRE_ZIP" -d dist/jre-tmp && mv dist/jre-tmp/*/* "$D/runtime/" && rm -rf dist/jre-tmp
printf '#!/bin/sh\nfor last; do :; done\ncat "$last"\n' > /tmp/fakecpp && chmod +x /tmp/fakecpp
(cd launcher && x86_64-w64-mingw32-windres --preprocessor=/tmp/fakecpp -O coff -i version.rc -o resource_windows_amd64.syso)
(cd launcher && GOOS=windows GOARCH=amd64 CGO_ENABLED=0 go build -ldflags="-s -w -H=windowsgui" -o ../"$D"/OpenStreetMap-Realms.exe .)
cp build/README.txt build/NOTICE.txt "$D/"
mkdir -p "$D/licenses" && cp web/licenses/* "$D/licenses/" && cp /usr/share/doc/libh2-java/copyright "$D/licenses/H2-copyright.txt" 2>/dev/null || true
(cd dist && zip -qr OpenStreetMap-Realms-$VER.zip OpenStreetMap-Realms)
ls -la dist/*.zip
