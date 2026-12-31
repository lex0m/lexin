#!/system/bin/sh
# 乐信：资源 -> javac -> R8 -> APK -> 签名与结构校验 -> 发布。
set -eu

W=$(cd "$(dirname "$0")" && pwd)
cd "$W"
OUT=$W/dist
DEBUG_BUILD=0
PUSH=0
for arg in "$@"; do
    case "$arg" in
        --debug) DEBUG_BUILD=1 ;;
        --push) PUSH=1 ;;
        -h|--help)
            printf '%s\n' '用法: sh build.sh [--debug] [--push]' \
                '  --debug  生成独立的诊断包和 mapping' \
                '  --push   成功后拷到 /data/local/tmp/lexin.apk' \
                '  工具链: JAVA_HOME、AAPT2、APKSIGNER_JAR、WXMOD_DIR' \
                '  签名: LEXIN_KEYSTORE、LEXIN_KS_PASS、LEXIN_KEY_PASS（可选）、LEXIN_KEY_ALIAS（默认 k）'
            exit 0 ;;
        *) printf '未知参数: %s\n' "$arg" >&2; exit 2 ;;
    esac
done

PY=$(command -v python3 2>/dev/null || true)
[ -n "$PY" ] || PY=/data/user/0/com.deepseek.harness/files/payload/bin/python3
PREFIX=${PREFIX:-}
if [ -z "$PREFIX" ]; then
    for cand in /data/user/0/com.deepseek.harness/files/payload/re/termux/usr /data/data/com.termux/files/usr; do
        if [ -x "$cand/bin/aapt2" ]; then PREFIX=$cand; break; fi
    done
fi
if [ -n "$PREFIX" ]; then
    JAVA_HOME=${JAVA_HOME:-$PREFIX/lib/jvm/java-21-openjdk}
    AAPT2=${AAPT2:-$PREFIX/bin/aapt2}
    APKSIGNER_JAR=${APKSIGNER_JAR:-$PREFIX/share/java/apksigner.jar}
fi
if [ -n "${JAVA_HOME:-}" ]; then
    JAVA=$JAVA_HOME/bin/java
    JAVAC=$JAVA_HOME/bin/javac
else
    JAVA=$(command -v java 2>/dev/null || true)
    JAVAC=$(command -v javac 2>/dev/null || true)
fi
AAPT2=${AAPT2:-$(command -v aapt2 2>/dev/null || true)}
M=${WXMOD_DIR:-$W/../wxmod}
R8=$M/tools/r8.jar
ANDROID_JAR=$M/libs/android-35.jar
# aapt2 2.19（Debian）读不了 android-35.jar 的 compact resource table；
# 资源链接用 API 34 的框架资源（属性/资源 ID 在本项目里完全相同），
# javac/R8 仍用 android-35.jar 提供新 API 签名。
AAPT2_JAR=${AAPT2_ANDROID_JAR:-$ANDROID_JAR}
XPOSED_JAR=$M/libs/api-82-aliyun.jar
DEXKIT_CP="$W/libs/dexkit.jar:$W/libs/flatbuffers.jar:$W/libs/kotlin-stdlib-1.9.24.jar"
KS=${LEXIN_KEYSTORE:-$W/keystore/debug.ks}
SALT=${LEXIN_ANCHOR_SALT_FILE:-$W/keystore/anchor.salt}
MISSING=0
need() {
    kind=$1
    label=$2
    path=$3
    if [ "$kind" = x ]; then
        [ -f "$path" ] && [ -x "$path" ] && return 0
    else
        [ -f "$path" ] && [ -r "$path" ] && [ -s "$path" ] && return 0
    fi
    printf '缺少 %s: %s\n' "$label" "${path:-(未配置)}" >&2
    MISSING=1
}
need x python3 "$PY"
need x java "$JAVA"
need x javac "$JAVAC"
need x aapt2 "$AAPT2"
need f apksigner.jar "${APKSIGNER_JAR:-}"
need f r8.jar "$R8"
need f android-35.jar "$ANDROID_JAR"
need f "aapt2 平台资源" "$AAPT2_JAR"
need f Xposed-API "$XPOSED_JAR"
for dep in dexkit.jar flatbuffers.jar kotlin-stdlib-1.9.24.jar annotations.jar; do
    need f "$dep" "$W/libs/$dep"
done
[ "$MISSING" = 0 ] || exit 3
need f 签名库 "$KS"
need f 构建盐文件 "$SALT"
[ "$MISSING" = 0 ] || exit 3
: "${LEXIN_KS_PASS:?请通过环境变量 LEXIN_KS_PASS 提供签名库口令}"
LEXIN_KEY_PASS=${LEXIN_KEY_PASS:-$LEXIN_KS_PASS}
export LEXIN_KS_PASS LEXIN_KEY_PASS
if [ -n "$PREFIX" ]; then
    export LD_LIBRARY_PATH="$PREFIX/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
fi

VERSION=$("$PY" "$W/tools/buildmeta.py" "$W/AndroidManifest.xml")
VER=${VERSION% *}
CODE=${VERSION##* }
printf '== 乐信 v%s (versionCode %s)%s ==\n' "$VER" "$CODE" \
    "$([ "$DEBUG_BUILD" = 1 ] && printf ' [debug]' || true)"

# 同一工作树只允许一个构建。未校验的中间文件一律留在临时目录。
LOCK=$W/.tmp-build.lock
if ! mkdir "$LOCK" 2>/dev/null; then
    echo '构建锁已存在；确认没有构建运行后再清理 .tmp-build.lock。' >&2
    exit 8
fi
B=
cleanup() {
    [ -z "$B" ] || rm -rf "$B"
    rmdir "$LOCK"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
mkdir -p "$OUT"
B=$(mktemp -d "$OUT/.tmp-build.XXXXXX")
mkdir -p "$B/gen" "$B/gen-src/io/github/lex0m/lexin" "$B/classes" "$B/dex"

if [ "$DEBUG_BUILD" = 1 ]; then DBG=true; SUFFIX=-debug; else DBG=false; SUFFIX=; fi
APK=$OUT/lexin-$VER$SUFFIX.apk
MAPNAME=mapping-$VER-$CODE$SUFFIX.txt
printf 'package io.github.lex0m.lexin;\n\nfinal class BuildFlags {\n    static final boolean DEBUG = %s;\n    static final String VERSION = "%s";\n}\n' \
    "$DBG" "$VER" > "$B/gen-src/io/github/lex0m/lexin/BuildFlags.java"

# 锚点表与生成类沿用原构建格式；两边同一份构建输入。
AK=$("$PY" -c '
import hashlib,sys
sys.path.insert(0, sys.argv[1])
from buildmeta import source_digest
with open(sys.argv[3], encoding="utf-8") as fh:
    salt = fh.read().strip()
bid,_ = source_digest(sys.argv[2])
print(hashlib.sha256(("lexin-anchor:"+salt+":"+bid).encode()).hexdigest()[:32])
' "$W/tools" "$W" "$SALT")
"$PY" "$W/tools/gen-anchorkey.py" "$B/gen-src/io/github/lex0m/lexin/AnchorKey.java" "$AK"
"$PY" "$W/tools/gen-anchordata.py" "$W/assets/anchors.json" \
    "$B/gen-src/io/github/lex0m/lexin/AnchorData.java" "$AK"
export LEXIN_ASSET_KEY="$AK"

echo '[1/7] aapt2 compile resources'
"$AAPT2" compile --dir "$W/res" -o "$B/res.zip"
echo '[2/7] aapt2 link + R.java'
"$AAPT2" link -o "$B/base.apk" -I "$AAPT2_JAR" --manifest "$W/AndroidManifest.xml" \
    --java "$B/gen" --min-sdk-version 28 --target-sdk-version 35 "$B/res.zip"

echo '[3/7] javac'
find "$W/src" "$B/gen-src" "$B/gen" -name '*.java' -type f -print > "$B/sources.raw"
LC_ALL=C sort "$B/sources.raw" | sed 's/\\/\\\\/g; s/"/\\"/g; s/.*/"&"/' > "$B/sources.txt"
"$JAVAC" -nowarn --release 11 -encoding UTF-8 -cp "$ANDROID_JAR:$XPOSED_JAR:$DEXKIT_CP" \
    -d "$B/classes" @"$B/sources.txt"

echo '[4/7] R8 (dex + shrink)'
# 把 class 汇成一个输入 JAR，避免 R8 的 @文件解析因项目路径含空格而拆错。
"$PY" - "$B/classes" "$B/classes.jar" <<'PY'
from pathlib import Path
import sys
import zipfile
root = Path(sys.argv[1])
with zipfile.ZipFile(sys.argv[2], "w") as z:
    for f in sorted(root.rglob("*.class")):
        z.write(f, f.relative_to(root).as_posix())
PY
"$JAVA" -cp "$R8" com.android.tools.r8.R8 --min-api 28 --release \
    --lib "$ANDROID_JAR" --lib "$XPOSED_JAR" --pg-conf "$W/proguard-rules.pro" \
    --pg-map-output "$B/mapping.txt" --output "$B/dex" \
    "$W/libs/dexkit.jar" "$W/libs/flatbuffers.jar" "$W/libs/kotlin-stdlib-1.9.24.jar" "$W/libs/annotations.jar" \
    "$B/classes.jar"
[ -s "$B/dex/classes.dex" ] && [ -s "$B/mapping.txt" ] || {
    echo 'R8 没有产出 classes.dex 或 mapping.txt' >&2; exit 5;
}

echo '[5/7] package'
"$PY" "$W/tools/package.py" "$B" "$W" "$B/unsigned.apk" "$VER" "$CODE"
echo '[6/7] sign'
CANDIDATE=$B/signed.apk
"$JAVA" -jar "$APKSIGNER_JAR" sign --ks "$KS" --ks-key-alias "${LEXIN_KEY_ALIAS:-k}" \
    --ks-pass env:LEXIN_KS_PASS --key-pass env:LEXIN_KEY_PASS --v4-signing-enabled false \
    --out "$CANDIDATE" "$B/unsigned.apk"
"$JAVA" -jar "$APKSIGNER_JAR" verify --print-certs "$CANDIDATE" > "$B/sign.txt" 2>&1 || {
    cat "$B/sign.txt" >&2; echo '签名校验失败' >&2; exit 6;
}
head -4 "$B/sign.txt"

echo '[7/7] verify'
# 不用破坏退出状态的 aapt2 | head 管道；校验的就是即将发布的文件。
"$AAPT2" dump badging "$CANDIDATE" > "$B/badging.txt"
BADGING=$(head -1 "$B/badging.txt")
case "$BADGING" in
    *"name='io.github.lex0m.lexin'"*"versionCode='$CODE'"*"versionName='$VER'"*) ;;
    *) printf '包名或版本不符: %s\n' "$BADGING" >&2; exit 7 ;;
esac
"$PY" "$W/tools/verify_apk.py" "$CANDIDATE" "$W" "$VER"

# 所有检查通过后才写入公开文件名；每个文件同文件系统 rename，互不共享临时文件。
if [ "$DEBUG_BUILD" != 1 ]; then cp "$CANDIDATE" "$B/latest.apk"; fi
mv -f "$B/mapping.txt" "$OUT/$MAPNAME"
mv -f "$CANDIDATE" "$APK"
if [ "$DEBUG_BUILD" != 1 ]; then mv -f "$B/latest.apk" "$OUT/lexin.apk"; fi
( cd "$OUT" && sha256sum *.apk > "$B/hashes" )
LC_ALL=C sort -k2 "$B/hashes" > "$B/SHA256SUMS"
mv -f "$B/SHA256SUMS" "$OUT/SHA256SUMS"

if [ "$PUSH" = 1 ]; then
    if cp -f "$APK" /data/local/tmp/lexin.apk 2>/dev/null; then
        echo 'pushed -> /data/local/tmp/lexin.apk'
    else
        echo 'push 失败（本地包已验证并保留）' >&2
        exit 9
    fi
fi
printf '\nDONE  %s\n' "$APK"
printf 'size  %s bytes\n' "$(wc -c < "$APK" | tr -d ' ')"
printf 'sha256 '; sha256sum "$APK"
printf 'map   %s\n' "$OUT/$MAPNAME"
