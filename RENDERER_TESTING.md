# OpenLTW renderer testing

## Availability

OpenLTW is already implemented in this MojoLauncher fork as the renderer backend
`opengles3_ltw`. It appears in the renderer selector when the launcher detects a compatible
Java runtime and finds `libltw.so` in its native library directory.

This experiment keeps GL4ES (`opengles2`) as the default and fallback. The selector label is
changed to **OpenLTW [TEST]** so the alternate renderer is easy to identify without forcing it
on every device.

## Selecting it

1. Open the selected instance's editor and open its Renderer selector.
2. Choose **OpenLTW [TEST]** and save the instance.
3. Launch the same Minecraft version and world used for a GL4ES comparison.
4. To roll back, return to the renderer selector and choose GL4ES, or choose the global default
   if the instance is configured to inherit it.

OpenLTW is intended for Minecraft 1.17 and newer and requires an OpenGL ES 3 context. If it
does not appear in the selector, the launcher did not detect the required runtime/library
combination.

## What LTW does

LTW is an OpenGL compatibility wrapper: it exposes desktop OpenGL-style functions over an
OpenGL ES context. It is not a GPU driver and does not replace Android's system GLES driver,
Mesa, Turnip, or the launcher's Vulkan driver paths. Depending on the device, game, and mods,
it may improve compatibility or performance, but it may also be slower or fail to launch.

## Build dependency

Android CI downloads the latest successful `output-aar` artifact from the upstream
`MojoLauncher/LTW` repository's `master` branch and verifies that the AAR contains both
`arm64-v8a/libltw.so` and `armeabi-v7a/libltw.so` before building the launcher. CI fails if
the dependency is missing or incomplete, rather than silently creating an APK without the
test backend.

The upstream artifact audited for this experiment was built from LTW commit
`ec0e899247bf79e93159c9e63e01cad2a54449d4` (2026-12-22). The downloaded AAR artifact ZIP
SHA-256 was
`b6a4748fdb4e90a47e0082ebbbe91a30d0a793ac0538e8f527ef7a1f1ed598f4`.

## Benchmark notes

No device-side FPS, frame-time, thermal, or battery benchmark is claimed by this source change.
Compare GL4ES and OpenLTW on the same device, Minecraft version, world, render distance,
resolution, and shader/mod configuration. Record startup success, average FPS, frame pacing,
visual correctness, and any thermal throttling. Keep whichever renderer is stable on the device;
do not assume LTW is automatically faster.


## Built-in Aligner compatibility fix

For Minecraft 1.21.11 and 26.1.x (the versions listed as compatible upstream), the launcher automatically adds the upstream Aligner
client mod when all of the following are true: OpenLTW is selected, the version uses
Fabric or Quilt, and no Aligner mod is already installed in that instance. If the
conditions no longer apply, only the launcher's own bundled JAR is removed.

The fix aligns vertex attribute offsets in `VertexFormat.Builder.add` to the
component type's required byte alignment. It addresses the highlighted-block rendering
artifact described by the upstream project; it is not a shader-cache, chunk-meshing,
or general FPS optimization.

Upstream source: https://github.com/artdeell/Aligner
License: MIT. The bundled upstream JAR includes its license notice.
