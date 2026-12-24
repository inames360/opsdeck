Run `./scripts/fetch-libv2ray.sh` from the repository root to download and SHA-256 verify
the pinned `libv2ray.aar` (v26.12.22) from https://github.com/2dust/AndroidLibXrayLite/releases
into this `app/libs/` folder, then rebuild (`:app:assemblePublicDebug` or `:app:assemblePublicRelease`).

OpsDeck's `XrayCoreBridge` automatically detects and activates `libv2ray.Libv2ray` at runtime once `libv2ray.aar` is bundled here.
