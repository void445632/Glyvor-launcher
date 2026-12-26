# Performance Notes

## Account avatar loading

The `AccountSpinner` optimization keeps account skin-face file reads and bitmap decoding off the UI thread.

- Preload the selected account skin face on `MojoApplication.sExecutorService` before refreshing the spinner.
- Load other account avatars lazily on the shared executor.
- Track accounts currently loading and already attempted to avoid duplicate background work.
- Use a cache generation counter so stale asynchronous loads cannot repopulate a cache after account data is refreshed.
- Clear avatar cache references when account data is reloaded.

These changes target launcher UI responsiveness. They are not a Minecraft renderer or in-game FPS optimization.

## Verification status

- Patch application and static post-patch assertions passed.
- Android compilation and device runtime testing must be verified by CI/device testing.

## Profile icon loading

Custom instance icon files are now decoded asynchronously through the shared launcher executor
instead of being read and decoded during profile-list binding. Decoding samples the source image
to approximately twice the displayed profile-icon size. A weak-key cache avoids retaining deleted
profile objects, and generation checks prevent an outdated in-flight decode from restoring an
icon after it is replaced. The profile editor preview uses the same asynchronous loading path.

This change is intended to reduce UI-thread disk work and bitmap allocation. It has not yet been
measured on a physical device, so no numerical responsiveness or memory improvement is claimed.


## OpenLTW native shader path

The launcher CI now builds LTW from the pinned upstream source commit
`ec0e899247bf79e93159c9e63e01cad2a54449d4` and replaces its shader wrapper with
`ltw-src-patches/shader_wrapper.c` before building the AAR.

The native change:
- Adds an optional process-local LRU cache for translated shader source, limited to 64
  entries and 4 MiB of source-plus-output data. It is disabled by default because cache
  lookup adds hashing, allocation, and a process-wide lock.
- Cache opt-in uses LTW_ENABLE_SHADER_SOURCE_CACHE=1 for controlled A/B tests only.
- When enabled, entries are keyed by original GLSL source, shader stage, and target GLES
  shading-language version; hash matches are verified against the full source text.
- The default path calls LTW's original converter directly, without the cache mutex.
- Correctly concatenates multiple strings passed to `glShaderSource` and treats negative
  source lengths as null-terminated strings.
- Fixes an error-path use-after-free in fragment-output shader patching.

The cache avoids repeating LTW's CPU-side GLSL conversion. It does **not** cache GPU
program binaries, skip driver shader compilation, or eliminate Minecraft chunk generation,
texture uploads, JVM warm-up, or mod initialization. Unique shaders still need to be
converted and compiled on first use.

No numerical FPS or frame-time improvement is claimed until the modified AAR is built
and tested on a physical device.


## Driver-side parallel shader compilation

The parallel-compilation bridge is opt-in and disabled by default. It can be enabled with
LTW_ENABLE_PARALLEL_SHADER_COMPILE=1 only for controlled device testing. Even then, LTW
exposes the desktop ARB alias only when the underlying GLES driver advertises
GL_KHR_parallel_shader_compile and exports glMaxShaderCompilerThreadsKHR.

This lets a game/runtime that uses the extension request background compiler threads and
poll shader/program completion without a blocking status query. It is a driver capability,
not a guarantee that every Minecraft version or mod uses it, and it cannot parallelize
chunk meshing, texture uploads, JVM warm-up, or mod initialization by itself.
