# Android sample

`WeekendsActivity.kt` is a short sample: an activity that calls `findCheapestWeekends` in its `lifecycleScope`, shows the weekends in a list and opens the `searchUrl` of a row in a Custom Tab.

It is source only. This repository's build and CI do not compile it: there is no Android plugin and no Android SDK here.

## Drop it into an Android Studio project

1. Make the library available: in this repository run `gradle publishToMavenLocal`, then add `mavenLocal()` to the `repositories` of your app's `settings.gradle.kts`. Or include this repository as a build: `includeBuild("../obo-travel-kotlin")` in `settings.gradle.kts`.
2. In the app module's `build.gradle.kts` add:

   ```kotlin
   implementation("com.onebookingonline:obo-travel-kotlin:0.1.0")
   implementation("androidx.browser:browser:1.8.0")
   ```

   The sample also uses Jetpack Compose with Material 3 and `lifecycle-runtime-ktx`, as a new "Empty Activity" project from Android Studio sets up.
3. Copy `WeekendsActivity.kt` into the app, change its `package` line to yours, and declare it in `AndroidManifest.xml` with a launcher intent filter.
4. Add `<uses-permission android:name="android.permission.INTERNET" />` to the manifest.

The library is not on Maven Central or any other registry. Build it only from the GitHub repository; a package with these coordinates on a registry is not ours.

Run it on a device or emulator: it makes one catalogue call when the activity starts. The weekend totals are indicative, from tracked prices; the search page the link opens shows live prices.
