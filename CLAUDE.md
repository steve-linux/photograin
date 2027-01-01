# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

Photograin is a non-destructive photo editor for Android (Kotlin + Jetpack Compose, OpenGL ES 3.0,
C++ via JNI), GPL-3.0-or-later, built to be published on F-Droid. Everything runs offline on the
phone: no Google Play Services, no proprietary dependencies, no network except the opt-in
OpenStreetMap tiles. Any new dependency, model or asset must have a GPL-3.0-compatible license and
be recorded in the README licence section (models also in `docs/MODELS.md`).

The project owner writes in Italian. Default strings (`res/values/strings.xml`) are English and
`res/values-it/strings.xml` is Italian: every user-visible string needs both. README, docs and the
manual are in Italian; code, KDoc comments and commit subjects are in English, in the style
`Area: what changes, as a sentence` (e.g. `Editor: …`, `RAW: …`, `Batch: …`).

## Build and test

Requires JDK 17+, Android SDK 36, NDK 27.0.12077973 (pinned for reproducible F-Droid builds), CMake 3.22.1.
Native libraries are git submodules under `app/src/main/cpp/` (LibRaw, librtprocess, libjxl, libavif, aom, ncnn):

```sh
git submodule update --init
git -C app/src/main/cpp/libjxl submodule update --init --depth 1 third_party/highway third_party/brotli third_party/skcms
git -C app/src/main/cpp/ncnn submodule update --init --depth 1 glslang

./gradlew assembleDebug                 # debug APK (applicationId suffix .debug)
./gradlew testDebugUnitTest             # JVM unit tests (app/src/test, plain JUnit, no Robolectric)
./gradlew testDebugUnitTest --tests 'io.github.steve_linux.photograin.GeometryTest'   # one test class
./gradlew lintDebug
```

Native code that has no Android dependency is tested on the host with g++ (same commands as CI in
`.github/workflows/build.yml`), e.g.:

```sh
g++ -O2 -Wall -std=c++17 -pthread -Iapp/src/main/cpp tools/hdr/hdr_test.cpp app/src/main/cpp/hdr_merge.cpp -o hdr_test && ./hdr_test
sh tools/raw/run_test.sh                # builds LibRaw + librtprocess + RAW pipeline, runs tools/raw/raw_test.cpp
```

Shaders (GLSL ES 3.00 strings in `render/Shaders.kt`) can be compiled and pixel-checked without a
device through WebGL2 in headless Chromium: see `tools/shader-check/README.md`
(`extract.py` → `check.js` / `render.js` / `glow.js` / `effects.js`). Run this after changing a shader.

CI: `build.yml` (host tests, unit tests, APK, lint) on every push/PR; `fdroid.yml` reproduces the
F-Droid build server from `fdroid/io.github.steve_linux.photograin.yml` when fdroid/, gradle/,
`.gitmodules` or `app/build.gradle.kts` change.

## Architecture

Package root `app/src/main/java/io/github/steve_linux/photograin/`:

- `model/` and `math/`: pure Kotlin, no Android imports, so they are unit-tested on the JVM. Keep
  logic here whenever possible and test it in `app/src/test`.
- `render/`: the GPU pipeline. `data/`: decoding, storage, AI runners, export writers, JNI wrappers.
  `ui/`: Compose screens, one subpackage per area (editor, home, batch, hdr, panorama, map, people…).
- `app/src/main/cpp/`: portable C++ (RAW decode/develop, DNG read/write, HDR, panorama, focus stack,
  codecs, ncnn model runners) plus thin `*_jni.cpp` bridges. Portable files must stay free of
  Android headers so the host tests keep building.

**The recipe.** An edit is `model/EditState` (adjustments, geometry, masks, retouch, frame, texts,
optics…), serialized as JSON with kotlinx.serialization by `data/RecipeStore` into app storage,
keyed by the photo's URI. The original is never modified. Recipes must stay backward compatible:
new fields need defaults, and a recipe that cannot be decoded is set aside (`UNREADABLE`), never
overwritten. Versions (duplicates), history/undo, copy-paste, presets, batch and sync all operate
on `EditState`.

**The pipeline** (`render/Pipeline.kt`), shared by live preview and export:
1. geometry: source texture → oriented/rotated/straightened/cropped (mipmapped);
2. blur: separable passes on a downsampled copy (local luminance for shadows/highlights, clarity, dehaze);
3. color: all global and per-mask adjustments in one shader (`Shaders.kt`, uniforms from `ShaderParams.kt`).

Steps 1–2 depend only on geometry, so moving a color slider reruns only step 3. Preview and export
use the same code with parameters relative to image size, so export matches the screen; export
(`render/Exporter.kt`) renders in tiles when the photo exceeds the GPU texture limit. Heavy AI steps
(denoise, object removal) run before the pipeline, on the original, and are recomputed at export.
A new adjustment therefore usually touches: the field in `model/` (with default), `ShaderParams`,
the shader, the UI panel, both string files, and often Lightroom preset import / copy-paste / reset.

**AI models** run through ncnn (Vulkan when available). Small models ship in
`app/src/main/assets/models/`; larger ones are optional "model packs" (`model/ModelPack`,
`data/ModelPacks`) that the user downloads from the GitHub release `models-1` and imports from
Settings; a pack is accepted only if its SHA-256 matches a known one. Conversion scripts for each
model live in `tools/<model>/`, provenance and licences in `docs/MODELS.md`. Code must fall back to
the next smaller model when a pack is missing or memory is low.

## F-Droid constraints

- No prebuilt binaries in the source tree except those listed under `scanignore` in the fdroid
  metadata; anything new that F-Droid's scanner would flag must be handled there.
- `versionCode`/`versionName` live in `app/build.gradle.kts`; each release also gets a
  `fastlane/metadata/android/{en-US,it-IT}/changelogs/<versionCode>.txt` and a new `Builds` entry in
  the fdroid yml.

## Website and docs

- `site/genera-sito.py` generates the website (Italian in `website/`, English in `website/en/`) and
  reads the version from `app/build.gradle.kts`. Do not change the site or publish it (Netlify or the
  manual `sito.yml` GitHub Pages workflow) unless Stefano explicitly asks. When an app change adds a
  feature the site does not describe yet, mention it to him instead of editing the site.
  Commits touching only the site carry `[skip netlify]`.
- Feature docs are in `docs/*.md` (Italian); the user manual is `docs/manuale/manuale.html`,
  rendered to PDF with `node docs/manuale/genera-pdf.js`. The README feature list is kept up to date
  with the app.
