# Third-party notices

OpsDeck is licensed under the GNU General Public License v3.0 (see `LICENSE`). It bundles or links the
following third-party components, each under its own license. Versions are those declared in
`app/build.gradle.kts`.

## Bundled native core

| Component | Where | License | Source |
|---|---|---|---|
| AndroidLibXrayLite (`libv2ray.aar`, `libgojni.so`) | `app/libs/libv2ray.aar` | LGPL-3.0 | https://github.com/2dust/AndroidLibXrayLite |
| Xray-core (compiled into `libgojni.so`) | inside the AAR | MPL-2.0 | https://github.com/XTLS/Xray-core |
| Go runtime / gomobile bindings | inside the AAR | BSD-3-Clause | https://github.com/golang/go, https://github.com/golang/mobile |
| `geoip.dat`, `geoip-only-cn-private.dat`, `geosite.dat` | AAR `assets/` | Licenses of their upstream data projects (v2fly / Loyalsoldier rule data). Check the AAR release you bundle. | https://github.com/v2fly/geoip, https://github.com/v2fly/domain-list-community |

`libv2ray.aar` is a separate, replaceable library: it is loaded through its public JNI API (`libv2ray.Libv2ray`),
and anyone can rebuild OpsDeck with a different build of the AAR, as LGPL-3.0 §4 requires. Its source code is
available at the URL above. Xray-core's MPL-2.0 source is available from XTLS.

## JVM / Android libraries

| Library | Version | License |
|---|---|---|
| Jetpack Compose (BOM), Material 3, material-icons-extended | 2025.12.00 | Apache-2.0 |
| AndroidX Activity, Fragment, Biometric, Lifecycle, WorkManager, Core | see build file | Apache-2.0 |
| Kotlin standard library, kotlinx-coroutines | 2.2.x / 1.9.0 | Apache-2.0 |
| JSch (mwiede fork) | 2.28.8 | BSD-3-Clause (JSch) |
| Bouncy Castle `bcprov-jdk18on` | 1.80 | Bouncy Castle License (MIT-style) |
| Gson | 2.10.1 | Apache-2.0 |
| OkHttp / Okio | 4.12.0 | Apache-2.0 |
| ZXing core | 3.5.3 | Apache-2.0 |

Test-only (not shipped): JUnit 4.13.2 (EPL-1.0), Robolectric 4.17 (MIT), Apache MINA SSHD 2.14.0 (Apache-2.0),
EdDSA-Java 0.3.0 (CC0-1.0), SLF4J simple 1.7.36 (MIT), AndroidX Test / work-testing (Apache-2.0).

The full texts of Apache-2.0, BSD-3-Clause, MPL-2.0, LGPL-3.0 and MIT are available at https://spdx.org/licenses/.
