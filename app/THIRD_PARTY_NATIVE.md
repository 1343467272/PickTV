# Native subtitle dependency lock

This project contains repository-local source trees and CMake targets for the
optional `picktv_ass` backend. Normal builds use the dependency-neutral JNI
fallback; Android builds enable the backend by default and may explicitly
disable it with `-PpicktvEnableLibass=false`.

Required lock data before enabling the backend:

- libass commit: `b2fe9d8770678a7b5271387d38c20657ebf3429a`
- freetype 2.13.3 archive SHA-256: `BC5C898E4756D373E0D991BAB053036C5EB2AA7C0D5C67E8662DDC6DA40C4103`
- fribidi 1.0.13 archive SHA-256: `F24E8E381BCF76533AE56BD776196F3A0369EC28E9C0FDB6EDD163277E008314`
- HarfBuzz 10.4.0 (commit `3ef8709829a5884517ad91a97b32b9435b2f20d1`), built by
  the repository-local CMake target and required for libass text shaping
- Android NDK and CMake versions

Reference upstream pins (update only through a reviewed dependency change):

- libass release marker: `0.17.5`
- freetype: `VER-2-13-3`
- fribidi: `v1.0.13`

CI must fail if any required checkout or checksum is missing. The verifier and
the opt-in CMake path validate deterministic hashes of every file in all four
source trees, including the repository CMake wrappers and generated FriBidi
tables. Do not fetch native sources implicitly from CMake or Gradle.

The repository includes CMake wrappers for FriBidi and libass, plus the pinned
HarfBuzz CMake port. Native shaping is not enabled unless all three local
targets and FreeType are available; host-installed libraries are intentionally
ignored. Generated FriBidi Unicode tables are checked in so cross compilation
does not execute host generators or download anything.

Run `app/src/main/cpp/third_party/verify_native_sources.ps1` before enabling
the native backend. The script validates the expected source layout and
libass release marker; archive SHA values above must be checked by the
dependency acquisition job.

For a fallback/diagnostic build, pass `-PpicktvEnableLibass=false` to Gradle.
The normal arm64-v8a and armeabi-v7a variants therefore exercise the pinned
libass path when all repository source/hash checks pass.
The property is forwarded to CMake only for that invocation; the default is
`OFF` and continues to build the dependency-neutral JNI fallback.
