# Product Flavor Configuration

This directory contains modular Gradle configuration files for each white-label brand flavor.

## Architecture

Instead of a large `productFlavors {}` block in `build.gradle.kts`, each brand has its own configuration file:

```
flavors/
├── README.md            # This file
├── load-flavors.gradle  # Auto-loader script (applied from build.gradle.kts); also defines getPeliasKey
├── oba.gradle           # OneBusAway (original brand)
├── agencyX.gradle       # Sample multi-region brand
├── agencyY.gradle       # Sample fixed-region brand
└── kiedybus.gradle      # KiedyBus (Poland)
```

## Adding a New White-Label Brand

### Step 1: Create Your Flavor Configuration

Copy `agencyX.gradle` (for multi-region) or `agencyY.gradle` (for fixed-region) and rename it to your brand name:

```bash
cp flavors/agencyX.gradle flavors/mybrand.gradle
```

Edit the file and update:

1. **Flavor name** - Change `agencyX {` to `mybrand {`
2. **Application ID** - Your unique package name (e.g., `com.mybrand.transit`)
3. **Pelias key reference** - Update `getPeliasKey(name)` (or use empty string)
4. **Region settings** - Set `USE_FIXED_REGION` and related fields
5. **Deep-link scheme** (optional) - Every brand answers to the shared `onebusaway://` scheme. If
   yours also needs its own (as `kiedybus.gradle` does), set the `deepLinkScheme` manifest
   placeholder — and only that; `BuildConfig.DEEP_LINK_SCHEME` is derived from it. See
   [`docs/DEEP_LINKING.md`](../../docs/DEEP_LINKING.md).

### Step 2: Create Resource Directory

Create minimal resources in `src/mybrand/res/`:

```
src/mybrand/
└── res/
    ├── values/
    │   ├── strings.xml          # Just app_name (required)
    │   ├── colors.xml           # Theme colors (required)
    │   └── do_not_translate.xml # API keys, URLs (required)
    └── mipmap-*/
    │   ├── ic_launcher.png      # App icon (all densities)
    │   └── ic_launcher_round.png
    └── values-night/
        └── colors.xml          # Theme colors (required)
```

#### Minimal strings.xml (thanks to placeholder system)

```xml
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">My Brand</string>
</resources>
```

That's it! All other branded strings use `%1$s` placeholders that automatically substitute your app name.

**Note:** A few strings are referenced directly in XML layout files and cannot use placeholders (the placeholder would display as literal text). These strings are handled programmatically in the Java code to support the app name substitution. You don't need to do anything special for these.

#### colors.xml

```xml
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <color name="brand_color">#YOUR_PRIMARY_COLOR</color>
    <color name="brand_color_dark">#YOUR_DARK_COLOR</color>
    <color name="theme_muted">#YOUR_MUTED_COLOR</color>
    <color name="theme_accent">#YOUR_ACCENT_COLOR</color>
    <!-- Primary color with a "df" alpha prefix (~87% opaque) -->
    <color name="tutorial_background">#dfYOUR_PRIMARY_COLOR</color>
    <color name="ic_launcher_background">#YOUR_PRIMARY_COLOR</color>
</resources>
```

Do **not** override the `stop_info_*` colors. They encode schedule deviation (early / on time /
late / no real-time), which is semantic rather than brand identity, and they are intentionally
independent of `brand_color` so a brand hue can never collide two states into the same color.
To override material 3 colors, please checkout the [theme builder](https://material-foundation.github.io/material-theme-builder).

#### do_not_translate.xml

```xml
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="apiv2_key">YOUR_GOOGLE_MAPS_API_KEY</string>
    <!-- Only if using custom regions API: -->
    <string name="regions_api_url">https://your-domain.com/regions.json</string>
</resources>
```

### Step 3: Generate Launcher Icons

Use [Android Asset Studio](http://romannurik.github.io/AndroidAssetStudio/icons-launcher.html) to generate icons for all densities:
- mdpi (48x48)
- hdpi (72x72)
- xhdpi (96x96)
- xxhdpi (144x144)
- xxxhdpi (192x192)

Those bitmaps only cover Android 7.1 and below. On Android 8.0 and up a brand without its own adaptive
icon shows OneBusAway's, so also add `mipmap-anydpi-v26/ic_launcher.xml`. Its background can be
`@color/ic_launcher_background` from your `colors.xml`; the colour has no effect without this file. If
you reuse the name `ic_launcher_foreground`, put it in `drawable-v24/`, or the default one overrides it.
See `src/kiedybus/res/` for an example.

### Step 4: Add Firebase Configuration (Optional)

Add your app's Firebase client info to `google-services.json`. See [`REBRANDING.md`](../../docs/REBRANDING.md) for detailed instructions.

**Note on API key security:** Firebase API keys in `google-services.json` are safe to commit to version control. Unlike server-side API keys, these client-side keys are designed to be embedded in apps and are protected by:
- Package name restrictions (the key only works for your specific app ID)
- SHA-1 certificate fingerprint restrictions (the key only works with your signing certificate)

The keys cannot be used by other apps or for server-side access.

### Step 5: Build

```bash
./gradlew assembleMybrandGoogleDebug
```

## Configuration Reference

### Multi-Region Configuration (like `agencyX.gradle`)

```groovy
buildConfigField "boolean", "USE_FIXED_REGION", "false"
// All FIXED_REGION_* fields should be null or placeholder values
```

### Fixed-Region Configuration (like `agencyY.gradle`)

```groovy
buildConfigField "boolean", "USE_FIXED_REGION", "true"
// Required: the app cannot start without a region name.
buildConfigField "String", "FIXED_REGION_NAME", "\"Your Region\""
// Not required to launch, but the fixed region can't reach a server without it.
buildConfigField "String", "FIXED_REGION_OBA_BASE_URL", "\"https://api.example.com/api\""
// ... configure all region bounds and features
```

`FIXED_REGION_NAME` is the only one of these the app will refuse to launch without — it's non-null
on the region model, so leaving it `null` throws from `RegionUtils.getRegionFromBuildFlavor()` on
first launch. The rest degrade quietly instead of crashing, which is worse to debug: a null
`FIXED_REGION_OBA_BASE_URL` installs cleanly and then can't load anything. `FIXED_REGION_OPEN311_*`
is genuinely optional — a brand with no Open311 endpoint leaves the base URL `null` and gets a
region with no Open311 servers.

## Benefits of This Architecture

1. **Isolation** - Each brand's config is self-contained
2. **Maintainability** - Easy to review PRs that add new brands
3. **Scalability** - build.gradle stays clean regardless of brand count
4. **Discoverability** - Clear pattern for new white-labelers to follow

## Troubleshooting

### Gradle build fails after adding a new flavor file

**Symptom:** Build fails with syntax errors or "Could not find method" errors.

**Cause:** The flavor `.gradle` file has a syntax error or incorrect structure.

**Solution:**
1. Verify the file uses `android.productFlavors { }` block (not just `productFlavors { }`)
2. Check for missing quotes, brackets, or commas
3. Ensure all `buildConfigField` values are properly quoted
4. Compare your file against a working example like `agencyX.gradle`

### String shows literal `%1$s` instead of the app name

**Symptom:** User sees text like "Welcome to %1$s!" instead of "Welcome to MyBrand!"

**Cause:** The string is being displayed without passing the format argument.

**Solution:**
1. Find where the string is used in Java/Kotlin code
2. Change `getString(R.string.my_string)` to `getString(R.string.my_string, getString(R.string.app_name))`
3. If the string is referenced in XML layout (`android:text="@string/..."`), you must set it programmatically instead:
   ```java
   TextView tv = findViewById(R.id.my_text_view);
   tv.setText(getString(R.string.my_string, getString(R.string.app_name)));
   ```

### App crashes with "Format string has wrong number of arguments"

**Symptom:** App crashes when displaying a string, with a `MissingFormatArgumentException`.

**Cause:** A translated string is missing the `%1$s` placeholder that exists in the English version.

**Solution:**
1. Check the translation file (`values-XX/strings.xml`) for the affected string
2. Ensure it has the same `%1$s` placeholder as the English version in `values/strings.xml`
3. Run `./gradlew lint` to check for `StringFormatInvalid` warnings

### New flavor doesn't appear in Android Studio

**Symptom:** After adding a new flavor file, it doesn't show up in Build Variants.

**Solution:**
1. Sync Gradle: File → Sync Project with Gradle Files
2. If that doesn't work, try: File → Invalidate Caches and Restart
3. Verify the flavor file is in the `flavors/` directory and ends with `.gradle`
