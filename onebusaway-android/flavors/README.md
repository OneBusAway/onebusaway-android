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

Run the commands in this guide from the repository root. Start with `agencyX.gradle` for a
multi-region brand or `agencyY.gradle` for a fixed region.

```bash
cp onebusaway-android/flavors/agencyX.gradle onebusaway-android/flavors/mybrand.gradle
```

Edit the file and update:

1. **Flavor name** - Change `agencyX {` to `mybrand {`
2. **Application ID** - Your unique package name (e.g., `com.mybrand.transit`)
3. **Pelias key reference** - Use `getPeliasKey("mybrand")` to read your brand's property.
4. **Region settings** - Set `USE_FIXED_REGION` and related fields
5. **Deep-link scheme** (optional) - Every brand answers to the shared `onebusaway://` scheme. If
   yours also needs its own (as `kiedybus.gradle` does), set the `deepLinkScheme` manifest
   placeholder — and only that; `BuildConfig.DEEP_LINK_SCHEME` is derived from it. See
   [`docs/DEEP_LINKING.md`](../../docs/DEEP_LINKING.md).

### Step 2: Create Resource Directory

Create your resources under `onebusaway-android/src/mybrand/res/`.

```
src/mybrand/
└── res/
    ├── values/
    │   ├── strings.xml          # Just app_name (required)
    │   ├── colors.xml           # Theme colors (required)
    │   └── do_not_translate.xml # Maps key and regions URL overrides
    ├── mipmap-*/
    │   ├── ic_launcher.png      # App icon (all densities)
    │   └── ic_launcher_round.png # Optional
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

#### Material 3 colors for light and dark themes

Changing `brand_color` alone leaves the default Material 3 colors on Compose screens.
Start with Agency X's [light palette](../src/agencyX/res/values/colors.xml) and
[dark palette](../src/agencyX/res/values-night/colors.xml).

```bash
mkdir -p onebusaway-android/src/mybrand/res/values onebusaway-android/src/mybrand/res/values-night
cp onebusaway-android/src/agencyX/res/values/colors.xml onebusaway-android/src/mybrand/res/values/
cp onebusaway-android/src/agencyX/res/values-night/colors.xml onebusaway-android/src/mybrand/res/values-night/
```

Generate both palettes with [Material Theme Builder](https://material-foundation.github.io/material-theme-builder).
Keep the sample resource names and replace the values in each file. Update each background
with its foreground (for example, `md_theme_primary` with `md_theme_onPrimary`), including
the primary and secondary container pairs. Set the surface tiers from
`md_theme_surfaceContainerLowest` through `md_theme_surfaceContainerHighest`.

In `values/colors.xml`, also update `brand_color`, `brand_color_dark`, `theme_muted`,
`theme_accent` and `tutorial_background`. Agency X uses `#904A42` for `md_theme_primary`
in light mode and `#FFB4A9` in dark mode. Both palettes inherit the error colors from `main`.
Switch the device between light and dark mode and check text contrast on buttons and cards.

If your adaptive icon references `@color/ic_launcher_background`, add a background color
inside `<resources>` in `values/colors.xml`. The Agency X palette omits this entry, so
the icon would otherwise keep the default green background.

```xml
<color name="ic_launcher_background">#904A42</color>
```

Do **not** override the `stop_info_*` colors. They encode schedule deviation (early / on time /
late / no real-time), which is semantic rather than brand identity, and they are intentionally
independent of `brand_color` so a brand hue can never collide two states into the same color.

#### do_not_translate.xml

If you omit `apiv2_key`, Android inherits it from `src/main/res/values/donottranslate.xml`,
as [KiedyBus](../src/kiedybus/res/values/do_not_translate.xml) does. The inherited key may
not authorize your application ID. For Google Maps, supply your own key for your package
and signing certificate. Override `regions_api_url` only for a custom regions directory.

```xml
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="apiv2_key">YOUR_GOOGLE_MAPS_API_KEY</string>
    <!-- Only if using custom regions API: -->
    <string name="regions_api_url">https://your-domain.com/regions.json</string>
</resources>
```

### Step 3: Generate Launcher Icons

Agency X and Agency Y supply `ic_launcher.png` for each density. KiedyBus also provides
the optional `ic_launcher_round.png`.

Use [Android Asset Studio](http://romannurik.github.io/AndroidAssetStudio/icons-launcher.html) to generate icons for all densities:
- mdpi (48x48)
- hdpi (72x72)
- xhdpi (96x96)
- xxhdpi (144x144)
- xxxhdpi (192x192)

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

### Trip planning and arrivals

The samples declare `USE_PELIAS_GEOCODING`, but the trip planner chooses the geocoder
by checking whether `PELIAS_API_KEY` is empty. To use Pelias, set `Pelias_mybrand` in
`onebusaway-android/gradle.properties`. Without a key, the app uses Android's `Geocoder`.

The old `ARRIVAL_INFO_STYLE` field is retired. Riders choose Time or Route in Settings.

### Multi-Region Configuration (like `agencyX.gradle`)

```groovy
buildConfigField "boolean", "USE_FIXED_REGION", "false"
// Keep the FIXED_REGION_* declarations so BuildConfig compiles.
```

The regions directory supplies the settings. Even the populated `FIXED_REGION_*`
values in `kiedybus.gradle` are unused while `USE_FIXED_REGION` is false.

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

Set `FIXED_REGION_SIDECAR_BASE_URL` and `FIXED_REGION_PLAUSIBLE_ANALYTICS_SERVER_URL`
only if the region uses those services. Keep each unused endpoint set to `"null"` in
the Gradle declaration, as in [agencyY.gradle](agencyY.gradle).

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
