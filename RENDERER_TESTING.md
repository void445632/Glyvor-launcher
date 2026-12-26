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

Android CI checks out the pinned upstream LTW source commit
`ec0e899247bf79e93159c9e63e01cad2a54449d4`, applies the optimized shader wrapper and
parallel-compilation bridge from `ltw-src-patches/`, builds the AAR, and verifies that both
`arm64-v8a/libltw.so` and `armeabi-v7a/libltw.so` are packaged before compiling the launcher.
The build therefore tests the modified native library rather than silently reusing an
unmodified upstream AAR.

## Benchmark notes

The native shader-conversion cache and gated parallel-compilation bridge are intended to
reduce shader-related first-use stalls when the device/runtime can use them. The ARB alias
is surfaced only if the native GLES driver exposes the KHR extension and function.
LTW logs whether native parallel shader compilation is available; check `latestlog.txt`
for the line beginning `LTW: parallel shader compilation`.

No device-side FPS, frame-time, thermal, or battery benchmark is claimed by this source change.
Compare the original and optimized OpenLTW builds on the same device, Minecraft version, world,
render distance, resolution, and shader/mod configuration. Record the first 60 seconds separately
from the later steady-state period, then repeat the same world load once more. Track average FPS,
1% low, frame-time spikes, visual correctness, and thermal throttling. This separates one-time
shader conversion/compilation from chunk generation and sustained rendering. Keep the build
that is stable on the device; do not assume the cache always improves performance.
