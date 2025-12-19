# SnapRemover

> **A lightweight, on-device Android Accessibility overlay to bulk-delete Snapchat Memories (100 at a time) and clean up your entire Following / Friends list automatically.**

---

## Why SnapRemover Exists

Snapchat finally introduced strict **storage limits on Memories**, forcing long-time users to either pay for recurring cloud storage plans or manually clear out years of saved Snaps.

The catch? Snapchat caps multi-selection at **100 Memories per batch**—and offers **no "Unfollow All" or "Delete All"** option. Clearing 5,000+ Memories and hundreds of followed public accounts by hand means hours of repetitive long-pressing, tapping, scrolling, confirming, and backing out of accidental profile taps.

**SnapRemover** eliminates that grind:
- **Zero root required** — powered by Android's built-in `AccessibilityService` and `GestureDescription` APIs.
- **Zero credentials or shady API hacks** — never asks for your Snapchat password or private tokens; it simply taps the real UI on your screen just like you would.
- **100% local & open** — no internet permission, no analytics, no data leaving your phone.

---

## Features

### 1. Bulk Delete Memories (100 Snaps per Batch)
- Automatically enters multi-select mode (`Select` button or long-press on the first thumbnail).
- Selects visible Memory tiles row-by-row and scrolls down automatically until the batch reaches **100** (configurable from **10 to 100**).
- Self-corrects if a tile is accidentally toggled off by reading Snapchat's live selection counter.
- Taps **Delete** (or **More → Delete**), confirms the deletion dialog, waits for deletion to finish, and loops to the next batch until all Memories are cleared (including any final partial batch under 100).

### 2. Automated Following & Friends Cleanup
- **Following List (`Edit → ✕ → Yes`)**:
  - Taps **Edit** in the top-right corner to switch bell icons into **✕** controls.
  - Repeatedly taps the top row's **✕** and confirms **Yes** on the `Remove?` modal.
  - Stays locked in Edit mode even while Snapchat's purple `"You've removed ..."` banner temporarily covers the `Following` and `Done` header.
  - **Smart Profile-Tap Recovery**: If a tap ever misses **✕** and opens a user's profile (including `SurfaceView`-rendered profiles), SnapRemover immediately presses **Back**, adjusts the horizontal tap offset, and retries **✕**.
- **My Friends Cleanup**:
  - Supports opening friend rows and walking through `Manage Friendship` → `Remove Friend` → `Remove` → `Back` (plus inline `Following` / `Subscribed` pills where present).
- Filterable in settings between **Auto (Following + Friends)**, **Following Only**, or **My Friends Only**.

### 3. Draggable Floating Overlay & Live UI Inspector
- Floats cleanly over Snapchat (`TYPE_ACCESSIBILITY_OVERLAY`)—drag it anywhere or collapse it to a minimal status pill (`—`).
- Live counters for current batch progress, total Memories deleted, and total accounts removed.
- Instant **Pause / Resume** and **Stop** controls at all times.
- Built-in **Inspect UI** button to dump the active window's accessibility tree into the app's diagnostic log for troubleshooting across Snapchat updates.

---

## Getting Started

### Option A: Install the Prebuilt APK
1. Download [`SnapRemover.apk`](./SnapRemover.apk) onto your Android phone (Android 8.0+ / API 26+).
2. Install the APK (allow installation from unknown sources if prompted).
   - *Android 13+ sideload note*: If the Accessibility toggle is greyed out as a "Restricted setting", open **Settings → Apps → SnapRemover → ⋮ (top right) → Allow restricted settings** first.
3. Open **SnapRemover** → tap **Open Accessibility Settings** → enable **SnapRemover Automation**.
4. Configure your **Batch Size** (default `100`), **Tap & Scroll Speed** (`Careful` / `Balanced` / `Fast`), and **Profile Cleanup Mode**.
5. Tap **Open Snapchat**, open **Memories** or **Profile → Following**, and press start on the floating overlay.

### Option B: Build from Source
```bash
# Requires JDK 17+ (tested with JDK 21) and Android SDK (compileSdk 36)
./gradlew testDebugUnitTest assembleDebug
```
The compiled APK will be generated at `app/build/outputs/apk/debug/app-debug.apk`.

---

## Project Structure

```text
app/src/main/java/com/snapremover/app/
├── MainActivity.kt                  # Setup, permissions, speed/batch config & live log viewer
├── data/
│   └── SettingsRepository.kt        # SharedPreferences persistence
├── model/
│   ├── AutomationConfig.kt          # Modes, speed presets, settings & live status models
│   └── UiSnapshot.kt                # Immutable AccessibilityNodeInfo tree snapshot
├── engine/
│   ├── SnapNodeMatchers.kt          # Pure-Kotlin UI matchers for Memories, Following & Friends
│   └── SnapAutomationEngine.kt      # Coroutine state machine with retry & Back-recovery logic
├── overlay/
│   └── FloatingOverlayController.kt # Draggable TYPE_ACCESSIBILITY_OVERLAY panel & compact pill
└── service/
    ├── SnapAccessibilityService.kt  # Android AccessibilityService & GestureDescription driver
    └── ServiceBridge.kt             # Reactive state bridge between service & UI
```

---

## Testing

All core UI matching rules and multi-batch / profile cleanup state machines are unit-tested on the JVM without requiring a live emulator:

```bash
gradle testDebugUnitTest
```

- `SnapNodeMatchersTest` — verifies selection count parsing, thumbnail deduplication, header exclusion, confirmation button safety (never tapping `Cancel` or `Block`), `Edit → Done → ✕ → Yes` matching, and custom-drawn row-0 coordinate targeting.
- `SnapAutomationEngineTest` — simulates multi-batch Memories deletion, `Following` `Edit → ✕ → Yes` cleanup across the `"You've removed ..."` banner, `SurfaceView` profile-open Back-recovery, and `Manage Friendship → Remove Friend` flows.

---

## Disclaimer

This tool automates standard touch interactions via Android Accessibility Services for managing your own account data. Use responsibly and keep an eye on the screen while automation runs; you can pause or stop at any moment from the floating overlay.
