# ColabMulti (GeckoView / Firefox engine)

8 floating windows, each with its own Google account (separate cookie jar via GeckoView contextId).
Uses Firefox's engine because Google blocks sign-in inside Android WebView.

Build: push to GitHub -> Actions -> "Build APK" -> download the ColabMulti-apk artifact.
The dependency is `geckoview:latest.release` (app/build.gradle.kts). If the build breaks on an API change, send me the error.
Not built or tested yet. Colab idle timeouts and quotas still apply.
