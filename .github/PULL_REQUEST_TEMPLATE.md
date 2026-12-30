## Summary

<!-- Describe what this PR changes and why. -->

## Checklist

- [ ] `./gradlew :app:verifyQualityGate --no-daemon` passes (0 violations)
- [ ] `./gradlew :core:common:testDebugUnitTest :core:ssh:testDebugUnitTest :core:ops:testDebugUnitTest :core:vpn:testDebugUnitTest :app:testPublicDebugUnitTest --no-daemon` passes
- [ ] `./gradlew :app:lintPublicDebug --no-daemon` passes with 0 errors
- [ ] No real IPv4 addresses, personal domains, keys, tokens, or `opsdeck-config*.json` exports added
