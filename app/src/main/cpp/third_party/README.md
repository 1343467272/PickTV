# Native subtitle dependencies

Release builds may place pinned source checkouts below this directory:

- `libass/` (libass, with `ASS_VERSION` recorded by the release build)
- `freetype/`
- `fribidi/`

`CMakeLists.txt` detects complete repository-provided targets and links them
only when all required dependencies are available; otherwise the JNI bridge
builds with strict lifecycle and input-limit fallback behavior.
`verify_native_sources.ps1` validates pinned SHA-256 sentinels for all three
source trees. CI/release jobs must run it before enabling
`PICKTV_ENABLE_LIBASS`.
