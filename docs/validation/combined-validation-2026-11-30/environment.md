# Environment

- Linux checkout, OpenJDK 21.0.13.1. Git checkout verified at the requested starting SHA.
- Gradle wrapper 9.6.0. The local distribution is missing and the connection to services.gradle.org failed with `java.net.SocketException: Network is unreachable`.
- No adb on PATH or /dev/kvm in the workspace. No emulator, physical tablet, external GNSS receiver, device-installed APK, or survey ground truth was exercised.
- CI provisions JDK 21, Android SDK platform 37.0 and build-tools 37.0.0. CI's library job blanks Android SDK environment variables and tests the standalone consumer against locally published artifacts.
