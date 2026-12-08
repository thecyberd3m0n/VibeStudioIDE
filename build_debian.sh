#!/bin/bash
set -e

echo "=== VibeStudio Standalone Build ==="

# 1. Ensure directories exist
mkdir -p libs/deps bin obj compiled_res gen_r build/extracted_aars

if [ ! -f "libs/android.jar" ]; then
    echo "=== Downloading Android API 30 platform jar ==="
    curl -sL "https://dl.google.com/android/repository/platform-30_r03.zip" -o libs/platform-30.zip
    unzip -q -j libs/platform-30.zip "android-11/android.jar" -d libs/
    rm -f libs/platform-30.zip
fi

# 2. Download dependencies via Maven (only compile scope)
echo "=== Resolving dependencies via Maven ==="
rm -rf libs/deps
mkdir -p libs/deps
mvn dependency:copy-dependencies -DoutputDirectory=libs/deps -DincludeScope=compile -q
rm -f libs/deps/collection-1.0.0.jar

# 3. Extract classes.jar and resources from all AAR files in libs/deps
echo "=== Extracting classes.jar and resources from AAR dependencies ==="
rm -rf build/extracted_aars
mkdir -p build/extracted_aars

EXTRA_PKGS=""
for aar in libs/deps/*.aar; do
    if [ -f "$aar" ]; then
        name=$(basename "$aar" .aar)
        mkdir -p "build/extracted_aars/${name}"
        unzip -q -o "$aar" -d "build/extracted_aars/${name}"
        cp "build/extracted_aars/${name}/classes.jar" "libs/deps/${name}.jar"
        
        if [ -d "build/extracted_aars/${name}/res" ]; then
            if [ -f "build/extracted_aars/${name}/AndroidManifest.xml" ]; then
                pkg=$(grep -o 'package="[^"]*"' "build/extracted_aars/${name}/AndroidManifest.xml" | cut -d'"' -f2)
                if [ -n "$pkg" ]; then
                    EXTRA_PKGS="${EXTRA_PKGS}:${pkg}"
                fi
            fi
        fi
    fi
done
EXTRA_PKGS=${EXTRA_PKGS#:}

# Deduplicate conflicting jars
rm -f libs/deps/annotation-1.1.0.jar libs/deps/annotation-1.0.0.jar libs/deps/annotation-1.2.0.jar libs/deps/annotation-1.6.0.jar
rm -f libs/deps/kotlin-stdlib-jdk7-*.jar libs/deps/kotlin-stdlib-jdk8-*.jar libs/deps/kotlin-stdlib-common-*.jar libs/deps/listenablefuture-*.jar

# Build Classpath for Kotlin / Java
CLASSPATH="libs/android.jar"
for j in libs/deps/*.jar; do
    CLASSPATH="$CLASSPATH:$j"
done



# 5. Packaging resources and generating R classes (aapt2, or legacy aapt when aapt2 cannot run)
echo "=== Packaging resources ==="
rm -rf obj compiled_res gen_r
rm -f bin/app_classes.jar bin/app.unsigned.apk bin/app.aligned.apk bin/*.dex
mkdir -p bin obj compiled_res gen_r

# Remove existing stale app R.java if present in app/src/main/java
rm -f app/src/main/java/com/vibestudio/app/R.java

VERSION_CODE=$(grep -E 'versionCode\s+[0-9]+' app/build.gradle | head -n 1 | awk '{print $2}')
VERSION_NAME=$(grep -E 'versionName\s+"[^"]+"' app/build.gradle | head -n 1 | cut -d'"' -f2)
VERSION_CODE=${VERSION_CODE:-5}
VERSION_NAME=${VERSION_NAME:-"0.1.1"}

# APP_ID overrides the package id (e.g. APP_ID=com.vibestudio.dev ./build.sh) so a dev build installs beside the main app.
# Must keep the same length as com.vibestudio.app (byte-patched termux paths). Default build is unchanged.
export ANDROID_DATA=${ANDROID_DATA:-/data} ANDROID_ROOT=${ANDROID_ROOT:-/system}
APP_ID=${APP_ID:-com.vibestudio.app}
mkdir -p build
MANIFEST=build/AndroidManifest.xml
sed "s#\${applicationId}#${APP_ID}#g" app/src/main/AndroidManifest.xml > "$MANIFEST"
RENAME_OPTS=""
RES_DIR=app/src/main/res
if [ "$APP_ID" != "com.vibestudio.app" ]; then
    RENAME_OPTS="--rename-manifest-package $APP_ID --custom-package com.vibestudio.app"
    # Non-default builds are visibly distinct: "VibeStudio IDE Debug" label and an orange (instead of cyan) icon.
    RES_DIR=build/res_variant
    rm -rf "$RES_DIR" && cp -r app/src/main/res "$RES_DIR"
    sed -i 's/#1ECFBA/#FF8A1E/g' "$RES_DIR"/drawable/ic_launcher*.xml
    sed -i 's#<string name="app_name">VibeStudio IDE</string>#<string name="app_name">VibeStudio IDE Debug</string>#' "$RES_DIR"/values/strings.xml
    sed -i 's#android:label="VibeStudio IDE"#android:label="VibeStudio IDE Debug"#g' "$MANIFEST"
    sed -i 's#<application #<application android:debuggable="true" #' "$MANIFEST"
fi


AAR_RES="drawerlayout-1.2.0 lifecycle-runtime-2.3.1 fragment-1.3.6 activity-1.2.4 editor-0.24.6 ext-tables-4.6.2"

if false; then  # Debian aapt2 (2.19) cannot compile to a directory; use legacy aapt
    aapt2 compile --dir "$RES_DIR" -o compiled_res/

    # Compile selected AAR resources safely
    for aar_name in $AAR_RES; do
        if [ -d "build/extracted_aars/${aar_name}/res" ]; then
            aapt2 compile --dir "build/extracted_aars/${aar_name}/res" -o compiled_res/ 2>/dev/null || true
        fi
    done

    AAPT2_LINK_CMD="aapt2 link $RENAME_OPTS -o bin/app.unsigned.apk -I libs/android.jar --manifest $MANIFEST --min-sdk-version 26 --target-sdk-version ${TARGET_SDK:-36} --version-code ${VERSION_CODE} --version-name ${VERSION_NAME} --replace-version --java gen_r --auto-add-overlay"
    if [ -d "app/src/main/assets" ]; then
        AAPT2_LINK_CMD="$AAPT2_LINK_CMD -A app/src/main/assets"; [ -d app/src/debug/assets ] && AAPT2_LINK_CMD="$AAPT2_LINK_CMD -A app/src/debug/assets"
    fi
    if [ -n "$EXTRA_PKGS" ]; then
        AAPT2_LINK_CMD="$AAPT2_LINK_CMD --extra-packages $EXTRA_PKGS"
    fi

    $AAPT2_LINK_CMD compiled_res/*.flat
else
    echo "=== aapt2 unusable on this system, falling back to legacy aapt ==="
    # Later -S dirs override earlier ones: AAR resources first, app resources last.
    AAPT_CMD="aapt package -f -m $RENAME_OPTS -J gen_r -M $MANIFEST -I libs/android.jar -F bin/app.unsigned.apk --min-sdk-version 26 --target-sdk-version ${TARGET_SDK:-36} --version-code ${VERSION_CODE} --version-name ${VERSION_NAME} --auto-add-overlay"
    for aar_name in $AAR_RES; do
        if [ -d "build/extracted_aars/${aar_name}/res" ]; then
            # Legacy aapt rejects the <id name="x"/> shorthand; rewrite it to <item type="id" name="x"/> in a copy.
            rm -rf "build/aapt_res/${aar_name}"
            mkdir -p build/aapt_res
            cp -r "build/extracted_aars/${aar_name}/res" "build/aapt_res/${aar_name}"
            find "build/aapt_res/${aar_name}" -path '*/values*/*.xml' -exec sed -i 's#<id name="\([^"]*\)" */>#<item type="id" name="\1"/>#g' {} +
            AAPT_CMD="$AAPT_CMD -S build/aapt_res/${aar_name}"
        fi

    done
    AAPT_CMD="$AAPT_CMD -S $RES_DIR"
    if [ -d "app/src/main/assets" ]; then
        AAPT_CMD="$AAPT_CMD -A app/src/main/assets"; [ -d app/src/debug/assets ] && AAPT_CMD="$AAPT_CMD -A app/src/debug/assets"
    fi
    if [ -n "$EXTRA_PKGS" ]; then
        AAPT_CMD="$AAPT_CMD --extra-packages $EXTRA_PKGS"
    fi

    $AAPT_CMD
fi


# 6. Compiling VibeStudio Java sources (including generated R.java files)
APP_CLASSPATH="$CLASSPATH"

echo "=== Compiling VibeStudio Java sources ==="
javac -source 1.8 -target 1.8 -d obj \
  -classpath "$APP_CLASSPATH" \
  $(find gen_r -name "*.java") \
  $(find app/src/main/java -name "*.java")

# 7. Converting bytecode to DEX (d8)
echo "=== Converting bytecode to DEX (d8) ==="
jar cvf bin/app_classes.jar -C obj . > /dev/null

DEX_LIBS=""
for j in libs/deps/*.jar; do
    DEX_LIBS="$DEX_LIBS $j"
done

d8 --min-api 24 --lib libs/android.jar --output bin/ bin/app_classes.jar $DEX_LIBS

# The app exceeds the 64K method limit, so d8 emits classes.dex, classes2.dex, ...
# Every one of them must be packaged or whole libraries (e.g. joni, used by TextMate) silently vanish.
DEX_FILES=$(cd bin && ls classes*.dex)
echo "=== Generated DEX files: $(echo $DEX_FILES | tr '\n' ' ')"

echo "=== Adding non-class resources from JAR dependencies ==="
for j in libs/deps/*.jar; do
    unzip -q -o "$j" -x "*.class" "META-INF/*" -d bin/res_extracted 2>/dev/null || true
done
if [ -d bin/res_extracted ]; then
    cd bin/res_extracted
    zip -q -r ../app.unsigned.apk .
    cd ../..
    rm -rf bin/res_extracted
fi

echo "=== Adding DEX files to APK ==="
./fetch_bootstrap.sh
# libtermux.so is built from source (app/src/main/cpp, same flags as CMakeLists.txt); arm64 only.
echo "=== Compiling libtermux.so (PTY JNI, clang) ==="
mkdir -p app/src/main/jniLibs/arm64-v8a
# Cross-compile against Termux's bionic headers (install_dependencies_debian.sh) with empty stub libs to satisfy the linker.
NDK_USR="$HOME/.local/share/ndk/data/data/com.termux/files/usr"
JNI_INC=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")/include
STUBS=build/stubs
mkdir -p $STUBS
for l in c log dl; do
  echo | clang-19 -shared -x c - -nostdlib -o $STUBS/lib$l.so -Wl,-soname,lib$l.so
done
clang++-19 --target=aarch64-linux-android30 -fuse-ld=/usr/bin/ld.lld-19 -nostdlibinc -nostdinc++ \
  -isystem "$NDK_USR/include/c++/v1" -isystem "$NDK_USR/include" -isystem "$NDK_USR/include/aarch64-linux-android" \
  -I"$JNI_INC" -I"$JNI_INC/linux" \
  -std=c++17 -shared -fPIC -O2 -fstack-protector-strong -fno-exceptions -fno-rtti -nostdlib -Wall -Wextra -Wno-unused-parameter \
  app/src/main/cpp/termux.cpp -o app/src/main/jniLibs/arm64-v8a/libtermux.so -L$STUBS -llog -lc -ldl

# Add native libraries (e.g. libtermux.so) into lib/ in the APK
if [ -d "app/src/main/jniLibs" ]; then
    echo "=== Adding native libraries to APK ==="
    mkdir -p lib
    cp -r app/src/main/jniLibs/* lib/
    zip -r -0 bin/app.unsigned.apk lib/
    rm -rf lib
fi

cd bin && aapt add app.unsigned.apk $DEX_FILES > /dev/null && cd ..

# Fail fast if any generated dex did not make it into the APK
for dex in $DEX_FILES; do
    if ! unzip -l bin/app.unsigned.apk | grep -qE " ${dex}$"; then
        echo "ERROR: ${dex} is missing from the APK" >&2
        exit 1
    fi
done

echo "=== Signing & Aligning APK ==="
# Override with KEYSTORE=/path/to/debug.keystore to sign with another key (e.g. to update an already installed build).
KEYSTORE="${KEYSTORE:-debug.keystore}"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkey -v -keystore "$KEYSTORE" -alias androiddebugkey -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
fi

jarsigner -keystore "$KEYSTORE" -storepass android -keypass android bin/app.unsigned.apk androiddebugkey > /dev/null

rm -f bin/app.aligned.apk
zipalign -v -p 4 bin/app.unsigned.apk bin/app.aligned.apk > /dev/null

APK_NAME="VibeStudio.apk"
if [ "$APP_ID" != "com.vibestudio.app" ]; then
    APK_NAME="VibeStudio-Dev.apk"
fi

apksigner sign --ks "$KEYSTORE" --ks-pass pass:android --min-sdk-version 26 --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out bin/$APK_NAME bin/app.aligned.apk

echo "=== VibeStudio Build Complete! APK generated at bin/$APK_NAME ==="