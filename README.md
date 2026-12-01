# Soccer Pro Aim — Android Overlay APK Project

This is a complete native Kotlin Android Studio project implementing the Soccer Stars **4-Bounce Goal Solver**, **Multi-Body Elastic Physics Preview**, **Screen Ball/Striker Scanner (`MediaProjection`)**, and **Floating Screen Overlay (`SYSTEM_ALERT_WINDOW`)**.

## How to Build the `.apk` (No PC Needed via GitHub Actions!)

1. Create a new repository on [GitHub](https://github.com/new) (can be Public or Private).
2. Upload all files from this extracted folder (make sure `.github/workflows/build-apk.yml` is included!).
3. Open the **Actions** tab in your GitHub repository -> wait ~1 minute for **Build Android APK** to finish.
4. Download the **soccer-pro-aim-debug-apk** artifact and install `app-debug.apk` on your Android phone.

## Or Build Locally in Android Studio
1. Open this folder in **Android Studio Hedgehog / Iguana+**.
2. Wait for Gradle sync -> click **Build -> Build Bundle(s) / APK(s) -> Build APK(s)**.

## How to Use on Android
1. Open **Soccer Pro Aim** -> tap **1. Grant Overlay Permission**.
2. Tap **2. Enable Screen Scanner** (allows auto-scanning the football & opponent discs on the pitch).
3. Tap **3. Start Floating Overlay** -> open Soccer Stars.
4. Tap **📐 Box** once to align the dotted green/blue pitch walls over your game table, then tap **💾 Save**.
5. In **🎯 Aim** mode: drag from your striker to compute the **4-Bounce Goal Solver**, then tap **🔓 Pass** so the guide stays locked on screen while you drag directly inside Soccer Stars!
