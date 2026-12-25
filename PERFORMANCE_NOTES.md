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