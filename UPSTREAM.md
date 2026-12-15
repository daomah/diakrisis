# Quartz 2.15.1 integration notes

## WebSocket builder exposes a runtime-only type

In an Android app with only `implementation("com.vitorpamplona.quartz:quartz:2.15.1")` for Nostr, compile this expression.

```kotlin
BasicOkHttpWebSocket.Builder { okhttp3.OkHttpClient() }
```

The builder is in `com.vitorpamplona.quartz.nip01Core.relay.sockets.okhttp`. Its constructor requires a client supplier. The Android module metadata lists OkHttp in androidRuntimeElements but omits it from androidApiElements. Compare the debugCompileClasspath and debugRuntimeClasspath dependency reports. The client is packaged but unavailable to the Kotlin compiler through Quartz alone.

A default client factory or an API dependency would make this easier. The current adapter binds the existing runtime client reflectively, with redirects disabled. Keep the socket factory test when upgrading and check any future shrinking rules.
