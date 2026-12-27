# Android source and binaries

Follow the [shared release guide](../../../docs/publishing/public-source-release.md) and the [production checklist](production-checklist.md). Build the standalone APK and Play bundle in separate Gradle invocations from the same clean commit. Keep the GitHub APK signing identity and the Play upload identity separate.

Distribute the full phone and Wear OS source, delivery modules, pinned submodules, dependency inventory and third-party notices. This includes Android Auto support, its manifest entries, media service, resources and tests. Test the archive independently and supply the [LGPL replacement materials](lgpl-replacement.md) that match the shipped build.
