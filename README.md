# CocktAIls

An offline-first cocktail library and household bar companion for Android. The app helps people track bottles at multiple locations, find and make drinks, record what they thought, and share their data without requiring a hosted service.

## Product documents

- [MVP specification](docs/product/MVP_SPEC.md)
- [Phase 1 plan](docs/planning/PHASE_1_PLAN.md)
- [Phase 1 implementation status](docs/planning/PHASE_1_STATUS.md)
- [Architecture decision records](docs/architecture/)
- [UI design direction and sketches](docs/design/)

## Repository layout

- `apps/androidApp/`: first-release native Android app (Compose).
- `apps/iosApp/`: future native iPhone app (SwiftUI); requires macOS/Xcode to build and sign.
- `shared/core/`: Kotlin Multiplatform domain, persistence, matching, and import/export behavior.
- `catalog-packs/iba-wikipedia-starter/`: separately licensed, attributed offline starter recipe pack.
- `catalogs/core/`: catalog pack policy and directory notes.
- `docs/`: product, architecture, and delivery decisions.

The first release targets Android. Shared Kotlin Multiplatform domain/data logic and a portable file format are intended to support a future native iPhone app. Household records stay on-device and can be shared by versioned file exchange. The Recipes screen offers an optional local install of eight source-attributed classics; see the pack notice and [bounded source review](docs/planning/CATALOG_DATA_REVIEW.md). Other cocktail or product datasets require separate source and license review. Optional product lookup, web discovery, Ollama Cloud suggestions, and an on-device Qwen model are independent capabilities; bottle intake and manual review do not require network access or a model.

## Build the Android app

Requirements: JDK 17 or newer, Android SDK Platform 36 and Build Tools 36.0.0, NDK 29.0.14206865, CMake 3.31.6, the pinned `third_party/llama.cpp` submodule, and network access to Maven Central and Google's Maven repository for first-time dependency resolution.

After cloning, initialize the native runtime submodule:

```bash
git submodule update --init --recursive
```

```bash
./gradlew :apps:androidApp:assembleDebug
```

The debug APK is created at `apps/androidApp/build/outputs/apk/debug/androidApp-debug.apk`. The Android app supports local ingredient and recipe entry, multiple homes, approximate stock levels, the offline starter recipes, recipe search/availability filters, tasting notes, shop suggestions, barcode capture/manual entry, photos, and manual backup/restore. The optional on-device model is not bundled; users import the reviewed GGUF file from device storage. See the [local AI licensing and verification notes](docs/licensing/LOCAL_AI.md) and the Phase 1 status for current checks and remaining physical-device validation.

## Current state

The product and architecture foundation is in place, and Android development has started. The current build includes multiple local homes, ingredient and recipe entry, approximate inventory tracking, recipe search/style filters, tasting notes, and shop insights. See the [Phase 1 plan](docs/planning/PHASE_1_PLAN.md) for the remaining milestones and the app READMEs for platform status.

## Offline recipe catalogue and pantry

See [the unified Cocktails experience](docs/planning/UNIFIED_COCKTAILS.md) for the three-stage design and acceptance checks.

1. Open **More → Catalogue updates → Manage catalogue**. If a catalogue is installed, tap **Manage**. Tap **Create token on GitHub**. Choose **Only select repositories**, select **CockTAIlsData** and grant **Actions** read-only access. This requires access to the private repository. Paste the fine-grained token into the app and tap **Connect and download**. Replace it when it expires. Keep it out of exports, chats and issue reports.
2. **Update daily** lets Android check when connected, including mobile data. **Check and update now** runs on demand. The phone encrypts the token using Android Keystore and sends it only to GitHub's API. Disconnect forgets it and keeps the offline catalogue. Removing the catalogue also disconnects. For offline installation, choose a trusted schema 8 review ZIP in the file picker. A successful ZIP import pauses daily updates.
3. Choose a home on **Cocktails** or **My Bar**. Open **My Bar → Resolve ingredient matches** for unresolved products, or choose an ingredient on a saved bottle detail. Bottles marked Out never count. Confirm a match locally or correct the barcode or size in My Bar.
4. Open **My Bar → Pantry** and check what you have. The default is empty. **Add basics** previews water, sugar, club soda, citrus fruit and juice, eggs, whites and yolks. Confirm to add available items and uncheck anything missing. Clear pantry affects just this home.
5. Use **Make now** for achievable versions, **Missing one** for near matches, or **All** to search the installed collection. Tap a result for quantities, version choices, substitutes, preparation steps, instructions and attribution. Results assume enough stock and exclude optional garnishes from availability.

The private catalogue is read-only and separate from personal recipes and starter packs. Personal catalogue favorites, history, notes and explicit family links are kept independently and included in household backups; the catalogue data and tokens are not. The device stores pantry selections and confirmed bottle matches per home. Changing bottle identity invalidates a saved match. **Manage** lets you update the collection from another ZIP, read source notices or remove the collection for all homes. Keep a copy of the ZIP for reinstalls. Never commit private packs or personal exports to this repository.

Updates come from successful main builds of the private recipe workflow. The app compares the SQLite digest before fetching anything beyond metadata. It verifies the GitHub archive digest, database digest, schema, integrity and recipe count before atomic replacement. It ignores candidate builds and keeps the installed collection on failure. Reopen the catalogue after a background update to see new recipes. The APK contains only the reader for this collection.
