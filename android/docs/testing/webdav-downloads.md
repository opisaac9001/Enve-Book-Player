# WebDAV downloads

WebDAV and Premiumize use the registered `WebDavTrackResolver` to hand provider tracks to `OfflineDownloadManager`. TorBox retains its existing resolver. All use the authenticated OkHttp download path, which follows redirects and removes connection credentials outside their original scope. `DownloadCalls` rejects HTTPS downgrades and redirect URLs containing user information before following them. Existing TLS and local-network certificate policy remains unchanged.

Build and install the debug app and instrumentation APK on the Pixel 7a:

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <serial> install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
python3 scripts/test-webdav-tls.py <serial>
```

The six tests exercise the real profile component, provider registrations, authenticated requests, and offline storage. They cover same-origin and cross-origin redirect chains for WebDAV, Premiumize, and TorBox; multi-track Premiumize files; redirect loops; user-information rejection; and TLS behavior. Each test uses a disposable profile and synthetic credentials.

The runner creates a temporary self-signed certificate and loopback servers, forwards their ports with `adb reverse`, and removes those forwards afterward. It installs no trust roots. The TLS test requires device DNS to resolve `localhost.direct` to loopback and internet access to `sha256.badssl.com` and `self-signed.badssl.com` for trusted and untrusted public-certificate checks. Without the runner's `webdav_tls_port` argument, that test is skipped.

For shared download behavior, also run `OfflineDownloadIntegrityTest` and `OfflineDownloadCancellationTest`. Live Premiumize account verification remains a separate check.
