# Shader check

Compiles the app's GLSL ES 3.00 shaders (`render/Shaders.kt`) in WebGL2 through headless
Chromium, and renders a few small images through the color shader to check Point Color and
chromatic aberration removal (automatic, purple and green, and manual Defringe), the color mix on hues between two bands, a photo behind a cutout, and the per-mask whites, blacks,
vibrance, sharpness, noise, curve and color grading, the glow from its bright-parts pass to the
photo, and the creative effects (halation, motion and zoom blur, light rays, fog and added light). No Android device or
SDK needed.

```sh
python3 tools/shader-check/extract.py app/src/main/java/io/github/steve_linux/photograin/render/Shaders.kt /tmp/shaders.json
node tools/shader-check/check.js /tmp/shaders.json    # compile and link every program
node tools/shader-check/render.js /tmp/shaders.json   # pixel checks, printed as JSON
node tools/shader-check/glow.js /tmp/shaders.json     # the glow through all its passes
node tools/shader-check/effects.js /tmp/shaders.json  # halation, motion and zoom blur, light rays, fog, added light
node tools/shader-check/effects.js /tmp/shaders.json photo.png /tmp/fx   # also saves each effect on photo.png
```

Needs Node.js with Playwright and its Chromium. WebGL2 accepts the same shader language as
OpenGL ES 3.0, so a shader that fails here will also fail on the phone.
