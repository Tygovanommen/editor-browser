#!/usr/bin/env bash
# A sandboxed PhpStorm with this plugin and two local test pages, for tests (e2e.sh).
#   tools/sandbox/demo.sh [demo-root]             new sandbox; default root /tmp/ebdemo; needs ./build.sh first
#   tools/sandbox/demo.sh --restart [demo-root]   quits and starts the same sandbox again, state kept
#                                                 (reinstalls the plugin from build/, so also for a new build)
#   tools/sandbox/demo.sh --probe [demo-root]     recompiles helper/Commands.java (loaded fresh for every command)
#   tools/sandbox/demo.sh --stop [demo-root]
# Starts PhpStorm with its own config / system / plugins under <root>/ide (your own PhpStorm and its settings are
# not touched; only the license key is copied) and serves <root>/site on http://127.0.0.1:$EBDEMO_PORT
# (server.py: also basic auth on /auth/ and slow / stalled / failing pages for the loading checks).
set -euo pipefail
cd "$(dirname "$0")/../.."
MODE=new
case "${1:-}" in --restart|--probe|--stop) MODE="${1#--}"; shift ;; esac
ROOT="${1:-/tmp/ebdemo}"
PORT="${EBDEMO_PORT:-8765}"
PS="${PHPSTORM_CONTENTS:-$HOME/Applications/PhpStorm.app/Contents}"
USER_CONFIG="${PHPSTORM_CONFIG:-$(ls -d "$HOME/Library/Application Support/JetBrains/PhpStorm"20* | tail -1)}"
JDK="$PS/jbr/Contents/Home/bin"
ZIP=$(ls build/distributions/editor-browser-*.zip | tail -1)
JCEF_LIB=$(ls -d "$PS"/plugins/*jcef*/lib | head -1)
CP=$(find "$PS/lib" "$JCEF_LIB" -name '*.jar' | tr '\n' ':')

case "$ROOT" in /tmp/*|/private/tmp/*) ;; *) echo "demo root must be under /tmp" >&2; exit 1 ;; esac
mkdir -p "$ROOT"
ROOT=$(cd "$ROOT" && pwd -P)
IDE="$ROOT/ide"
H="$ROOT/helper-build"

stop() {
  local pid
  pid=$(cat "$ROOT/ide.pid" 2>/dev/null || true)
  if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
    echo "stopping the sandboxed PhpStorm"
    # quit through the helper so settings and open tabs are saved; a kill (fallback) saves nothing
    rm -f "$ROOT/cmd/"*.cmd
    tools/sandbox/cmd.sh -d "$ROOT" quit >/dev/null 2>&1 || true
    for _ in $(seq 1 60); do kill -0 "$pid" 2>/dev/null || break; sleep 0.5; done
    kill "$pid" 2>/dev/null || true
    while kill -0 "$pid" 2>/dev/null; do sleep 0.5; done
    sleep 2 # the launcher of a new instance would otherwise find the old one's lock and hand over to it
  fi
  rm -f "$ROOT/cmd/"*.cmd
}

stop_server() {
  local pid
  pid=$(cat "$ROOT/server.pid" 2>/dev/null || true)
  [ -n "$pid" ] && kill "$pid" 2>/dev/null || true
  rm -f "$ROOT/server.pid"
}

start_server() {
  stop_server
  # a file server, with HTTP basic auth on /auth/ and slow / failing test pages (tools/sandbox/server.py)
  nohup python3 -I "$PWD/tools/sandbox/server.py" "$PORT" "$ROOT/site" >"$ROOT/server.log" 2>&1 &
  echo $! > "$ROOT/server.pid"
}

probe() {
  rm -rf "$H/commands" && mkdir -p "$H/commands"
  "$JDK/javac" --release 21 -proc:none -nowarn -cp "$CP:build/main" -d "$H/commands" tools/sandbox/helper/Commands.java
}

install_plugins() {
  rm -rf "$IDE/plugins" "$H/classes"
  mkdir -p "$IDE/plugins/ebdemo-helper/lib" "$H/classes"
  (cd "$IDE/plugins" && unzip -q "$OLDPWD/$ZIP")
  # the test helper (tools/sandbox/helper), only ever installed here
  "$JDK/javac" --release 21 -proc:none -nowarn -cp "$CP:build/main" -d "$H/classes" tools/sandbox/helper/ShotHelper.java
  cp -R tools/sandbox/helper/META-INF "$H/classes/"
  (cd "$H/classes" && zip -qr "$IDE/plugins/ebdemo-helper/lib/ebdemo-helper.jar" .)
  probe
}

start() {
  echo "starting sandboxed PhpStorm (log: $IDE/log/idea.log)"
  PHPSTORM_VM_OPTIONS="$IDE/phpstorm.vmoptions" nohup "$PS/MacOS/phpstorm" "$@" >>"$IDE/log/stdout.log" 2>&1 &
  echo $! > "$ROOT/ide.pid"
}

case "$MODE" in
  stop) stop; stop_server; exit 0 ;;
  probe) probe; exit 0 ;;
  restart) stop; install_plugins; start_server; start; exit 0 ;;
esac

stop
stop_server
rm -rf "$ROOT"
mkdir -p "$ROOT/site" "$ROOT/project"

cat > "$ROOT/site/index.html" <<'EOF'
<!doctype html>
<html><head><title>EB Home</title><link rel="icon" href="/favicon.png"></head>
<body>
  <h1>Editor Browser test page</h1>
  <p><a id="next" href="/second.html">Second page (same tab)</a></p>
  <p><a id="blank" href="/third.html" target="_blank">Third page (target=_blank: new tab)</a></p>
</body></html>
EOF
# a 1x1 PNG, just enough for BrowserFavicons to decode and scale into a tab icon
echo "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=" \
  | base64 -D > "$ROOT/site/favicon.png"
cat > "$ROOT/site/second.html" <<'EOF'
<!doctype html>
<html><head><title>EB Second</title></head><body><h1>Second</h1><a href="/">home</a></body></html>
EOF
cat > "$ROOT/site/third.html" <<'EOF'
<!doctype html>
<html><head><title>EB Third</title></head><body><h1>Third</h1></body></html>
EOF
# console errors: one logged, one thrown
cat > "$ROOT/site/error.html" <<'EOF'
<!doctype html>
<html><head><title>EB Errors</title></head><body><h1>Errors</h1>
<script>console.error('boom'); undefinedFunction();</script></body></html>
EOF
# a page with a dev-server client (Vite's): saving a front-end file leaves it to the dev server
cat > "$ROOT/site/hmr.html" <<'EOF'
<!doctype html>
<html><head><title>EB HMR</title><script type="module" src="/@vite/client"></script></head><body><h1>HMR</h1></body></html>
EOF
# downloads and the caret: a text field, a download link and a slow download (server.py /download/<ms>)
cat > "$ROOT/site/form.html" <<'EOF'
<!doctype html>
<html><head><title>EB Form</title></head><body><h1>Form</h1>
<input id="q" style="font-size:20px" placeholder="type here">
<p><a id="dl" href="/doc.pdf" download="report.pdf">Download report</a></p>
<p><a id="slow" href="/download/6000">Slow download</a></p>
</body></html>
EOF
# the link preview (the hovered link's URL over the page's bottom corner): a long URL, a non-ASCII path, a link in
# the bottom-left corner (where the preview shows: it moves to the right)
cat > "$ROOT/site/links.html" <<EOF
<!doctype html>
<html><head><meta charset="utf-8"><title>EB Links</title></head><body style="margin:0"><h1>Links</h1>
<p><a id="short" href="/second.html">Second</a></p>
<p><a id="long" href="/second.html?q=$(printf 'abcdefghij%.0s' $(seq 1 60))&end=last">Long</a></p>
<p><a id="cafe" href="/caf%C3%A9.html">Café</a></p>
<p id="none">no link here</p>
<a id="corner" href="/third.html" style="position:fixed;left:0;bottom:0;padding:10px">Corner</a>
</body></html>
EOF
# share preview: Open Graph / Twitter tags; the image is the 1x1 favicon (so the popover says it is too small)
cat > "$ROOT/site/share.html" <<EOF
<!doctype html>
<html><head><title>EB Share</title>
<meta property="og:title" content="EB Share card">
<meta property="og:description" content="What a link to this page shows">
<meta property="og:image" content="http://127.0.0.1:$PORT/favicon.png">
<meta property="og:url" content="http://127.0.0.1:$PORT/share.html">
<meta property="og:site_name" content="EB Site">
<meta name="twitter:card" content="summary_large_image">
</head><body><h1>Share</h1></body></html>
EOF
# HTTP basic auth (server.py: user eb, password secret)
mkdir -p "$ROOT/site/auth"
cat > "$ROOT/site/auth/index.html" <<'EOF'
<!doctype html>
<html><head><title>EB Signed In</title></head><body><h1>Behind basic auth</h1></body></html>
EOF
# light / dark mode: the title says which prefers-color-scheme the page sees, and follows changes
cat > "$ROOT/site/scheme.html" <<'EOF'
<!doctype html>
<html><head><title>EB Scheme</title></head><body><h1>Color scheme</h1>
<script>
  var dark = matchMedia('(prefers-color-scheme: dark)');
  function show() { document.title = 'EB Scheme ' + (dark.matches ? 'dark' : 'light'); }
  dark.addEventListener('change', show); show();
</script></body></html>
EOF
# a page that supports both schemes: Chromium draws its dark canvas behind it when it is dark
cat > "$ROOT/site/both.html" <<'EOF'
<!doctype html>
<html><head><meta name="color-scheme" content="light dark"><title>EB Both</title></head><body><h1>Both</h1></body></html>
EOF
# clear site data: the title shows a cookie and a localStorage value the page set before
cat > "$ROOT/site/storage.html" <<'EOF'
<!doctype html>
<html><head><title>EB Storage</title></head><body><h1>Storage</h1>
<script>
  var c = /(?:^|; )eb=([^;]*)/.exec(document.cookie);
  document.title = 'EB Storage cookie=' + (c ? c[1] : '-') + ' local=' + (localStorage.getItem('eb') || '-');
</script></body></html>
EOF
echo "http://127.0.0.1:$PORT/second.html" > "$ROOT/project/links.md"
# an HTML file of the project (Open In › Browser Tab); its script, loaded by a relative path, sets the title
mkdir -p "$ROOT/project/web pages"
cat > "$ROOT/project/web pages/page.html" <<'EOF'
<!doctype html>
<html><head><title>EB Local (script not loaded)</title><script src="page.js"></script></head>
<body><h1>A file of the project</h1></body></html>
EOF
echo "document.title = 'EB Local';" > "$ROOT/project/web pages/page.js"
echo "console.log('app');" > "$ROOT/project/app.js"
echo "<?php echo 'hi';" > "$ROOT/project/index.php"
# PDFs (Chromium's PDF viewer): doc.pdf has 3 pages with "EB needle" on each, doc-1page.pdf 1 page; in the project
# (opened as a file) and on the site (as a link, and at /pdf without .pdf, see server.py)
python3 -I - "$ROOT" <<'PY'
import sys

def pdf(path, pages):
    objs = ["<< /Type /Catalog /Pages 2 0 R >>", None, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"]
    kids = []
    for i in range(pages):
        text = f"BT /F1 24 Tf 72 700 Td (EB PDF page {i + 1} of {pages}: EB needle) Tj ET".encode()
        objs.append(f"<< /Length {len(text)} >>\nstream\n{text.decode()}\nendstream")
        objs.append(f"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents {len(objs)} 0 R "
                    f"/Resources << /Font << /F1 3 0 R >> >> >>")
        kids.append(f"{len(objs)} 0 R")
    objs[1] = f"<< /Type /Pages /Kids [{' '.join(kids)}] /Count {pages} >>"
    out, offsets = bytearray(b"%PDF-1.4\n"), []
    for n, body in enumerate(objs, 1):
        offsets.append(len(out))
        out += f"{n} 0 obj\n{body}\nendobj\n".encode()
    xref = len(out)
    out += f"xref\n0 {len(objs) + 1}\n0000000000 65535 f \n".encode()
    out += "".join(f"{o:010d} 00000 n \n" for o in offsets).encode()
    out += f"trailer\n<< /Size {len(objs) + 1} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n".encode()
    open(path, "wb").write(out)

root = sys.argv[1]
pdf(f"{root}/project/doc.pdf", 3)
pdf(f"{root}/project/doc-1page.pdf", 1)
pdf(f"{root}/site/doc.pdf", 3)
PY

mkdir -p "$IDE/config/options" "$IDE/system" "$IDE/log"
cp "$USER_CONFIG/phpstorm.key" "$IDE/config/" 2>/dev/null || echo "no phpstorm.key: PhpStorm will ask for a license"
cp "$USER_CONFIG/disabled_plugins.txt" "$IDE/config/" 2>/dev/null || true
install_plugins

cat > "$IDE/config/options/trusted-paths.xml" <<EOF
<application>
  <component name="Trusted.Paths.Settings">
    <option name="TRUSTED_PATHS">
      <list>
        <option value="$ROOT" />
      </list>
    </option>
  </component>
</application>
EOF
cat > "$IDE/config/options/ide.general.xml" <<EOF
<application>
  <component name="GeneralSettings">
    <option name="confirmExit" value="false" />
    <option name="showTipsOnStartup" value="false" />
  </component>
</application>
EOF

{
  cat "$PS/bin/phpstorm.vmoptions"
  echo "-Didea.config.path=$IDE/config"
  echo "-Didea.system.path=$IDE/system"
  echo "-Didea.plugins.path=$IDE/plugins"
  echo "-Didea.log.path=$IDE/log"
  echo "-Didea.trust.all.projects=true"
  echo "-Didea.initially.ask.config=never"
  echo "-Debdemo.dir=$ROOT"
} > "$IDE/phpstorm.vmoptions"

start_server
start "$ROOT/project"
