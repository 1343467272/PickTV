# PickTV Android Node runtime

The first Android build downloads the official
`nodejs-mobile-react-native@18.20.4` npm archive and verifies SHA-256
`abd4b954dc69ddedb57c1e44906e84ffe7cbb21674faf43c85fa60257122bd12`.
Only `libnode.so` for `arm64-v8a` and `armeabi-v7a` is extracted into the
module build directory. The archive and generated binaries are not source
files and remain in the Gradle cache/build output.

The JNI wrapper is linked with a 16 KiB maximum page size. The upstream
Node.js Mobile 18 binary uses 4 KiB ELF load alignment, so Android's
`android:pageSizeCompat="enabled"` compatibility mode remains required on
devices using 16 KiB pages.

The Node.js Mobile license is available in `LICENSE`.
The Node.js 18.20.4 license is available in `NODE_LICENSE`; bundled
third-party attribution is documented in `THIRD_PARTY_NOTICES.md`.
