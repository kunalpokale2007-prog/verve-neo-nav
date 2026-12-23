# Verve Neo Nav Bridge (Android)

Pre-configured with your HUD settings from Verve Neo Lab:
- Theme: night
- Layout: full
- Units: km/h
- Clock safe area: none
- Minimum upload cooldown: 15s
- Vibrate on upcoming turn: ON (<= 150m)

## Two ways to turn this into an APK

### Option A: Android Studio (simplest)
1. Unzip `VerveNeoNavBridge.zip`.
2. Open the `VerveNeoNavBridge` folder in **Android Studio**.
3. Wait for Gradle sync to finish, then click **Build -> Build Bundle(s) / APK(s) -> Build APK(s)** (or plug in your Android phone and press **Run**).

### Option B: Build in the cloud with GitHub (no Android Studio needed)
1. Create a new GitHub repo and upload the unzipped files inside `VerveNeoNavBridge/`.
2. Open the **Actions** tab -> **Build Debug APK** -> wait ~3 minutes.
3. Download `verve-neo-nav-debug-apk` and install `app-debug.apk` on your Android phone.

## Using it on your bike
1. Close or disconnect CoolWear Pro so the watch is free for Bluetooth.
2. Open **Verve Neo Nav**, tap **Enable Google Maps Notification Access**, and allow it.
3. Tap **Connect VERVE NEO** (keep the watch nearby).
4. Start navigation in **Google Maps**. The watch updates when turns/roads change (with a 15s minimum cooldown to protect watch flash memory).
