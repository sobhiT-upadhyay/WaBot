# CalmPing Roadmap

Deferred items kept out of the core release to keep scope small and reliable:

1. **Quick Settings Busy Presets (`PauseTile`)**
   - `PauseTile` currently toggles Active / Paused from Android Quick Settings.
   - Next: cycle through Active → Paused → Busy 1h (`In a meeting` / `Driving`) with subtitle updates.

2. **Adaptive Dark Theme (`values-night/`)**
   - App currently uses the light Warm Paper palette in `UiKit.java` and `res/values/colors.xml`.
   - Next: add a dark Warm Espresso palette matching the same WCAG AA contrast ratios.

3. **JUnit Migration**
   - Move `tests/LogicTest.java` into standard Gradle unit tests (`app/src/test/java/`) so `./gradlew test` runs them directly.

4. **SHA-256 Verification for Offline `.gguf` Models**
   - Optionally verify checksums when importing known Qwen / Llama GGUF presets.

5. **Per-Contact Example Boost**
   - Tag imported/learned pairs with optional contact IDs so `ReplyStore` ranks past replies with that exact person ahead of general tier examples.
