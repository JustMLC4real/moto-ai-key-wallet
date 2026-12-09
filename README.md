# Moto AI Key Wallet

Hold the AI key on a Motorola phone to open the Google Wallet pay screen, the way an iPhone opens Apple Pay. An LSPosed module.

Tested on the Motorola Edge 70 Pro (`merc`), Android 17, build A171WMH.44-25, with Vector (LSPosed) and Google Wallet.

## What it does

| AI key | Before | With this module |
| --- | --- | --- |
| Press and hold, set to **No action** | Nothing | Google Wallet pay screen: your default card, ready to hold against the terminal |
| Press and hold, set to **Motorola Qira** | Qira | Qira (untouched) |
| Double press | As set in Motorola's menu | Unchanged |

How long you hold is set with the **Press and hold duration** slider in Motorola's AI key settings (0.25 to 1 second). Measured on the phone: the pay screen request came 0.25, 0.5, 0.75 and 1.0 s after the key went down at those slider settings, and the pay screen was on screen about 60 ms later. A shorter press does nothing.

- **Unlocked:** the pay screen opens straight away.
- **On the lock screen:** you get the normal unlock prompt once (fingerprint, face or PIN, no time pressure). The pay screen opens as soon as you are unlocked. Screen off, or 30 seconds without unlocking, cancels it.
- **Screen off while the pay screen is open:** it is closed at the power button press, without an animation, so turning the screen back on shows the lock screen and not your card.

Google only lets you pay from an unlocked phone, so the unlock cannot be skipped. Apple Pay has the same rule (Face ID or Touch ID).

## Why a module is needed

Motorola's AI key is handled in `system_server` by `com.motorola.server.policy.mykey.MykeyGestureManager`. Its long-press code launches an app only on Japanese models (`isFuji()` or `isJapanCustom()`), where it is used for payment apps such as PayPay, au PAY, Rakuten Pay and d払い. On every other model it logs `not Fuji and not JapanCustom` and does nothing, which is why the menu only offers Qira or No action for press and hold.

The module hooks `doPressAction(String, Boolean)`. After the stock code ran, it checks that the long press came from the AI key, that the stock code did nothing (not a Japanese model) and that press and hold is set to No action (`tap_app_quick_press_hold = 0`). Only then does it open the pay screen, through Motorola's own `launchSpecialApp()`: the same method the stock code uses for single and double presses.

Two detectors watch the AI key. Android's `PhoneWindowManager` reads the duration slider (`quick_button_long_press_duration_ms`) but never reports a long press for this key; Motorola's `FwkKeyGestureHandler`, which calls `doPressAction`, ignores the slider and always waits 600 ms. While press and hold is set to No action, the module hooks `FwkMotoSingleKeyGestureDetector$SingleKeyRule#getLongPressTimeoutMs()` for the AI key rule and returns the slider value, so Motorola's own timer uses it. No extra timer is added. With Qira or another stock choice, Motorola's 600 ms stays.

On the lock screen it does not open Wallet directly. Wallet's pay screen asks to dismiss the keyguard itself and asks again a second later; the second request swaps the fingerprint prompt for the PIN screen before you can touch the sensor. The module instead asks the window manager to dismiss the keyguard once and opens the pay screen after `ACTION_USER_PRESENT`.

## Requirements

- A Motorola phone with an AI key. Tested on the Edge 70 Pro; other models with the same `MykeyGestureManager` should work.
- Root with Vector, LSPosed or another LSPosed-compatible framework (Xposed API 93+).
- Google Wallet with a payment card.

## Install

1. Install `MotoAiKeyWallet-v1.0.apk` like any app.
2. In Vector/LSPosed, enable **Moto AI Key Wallet** and tick **System Framework** in its scope. It shows as "Requested by this module"; nothing else needs ticking.
3. Soft reboot or reboot.
4. In **Settings → AI key → Press and hold**, choose **No action**. The hold duration slider on that screen still decides how long you hold.

## Use

Hold the AI key. Unlock if the phone asks. Hold the phone against the terminal.

To go back to Qira, choose **Motorola Qira** in the AI key menu; the module then stays out of the way. To remove the module, disable it in Vector/LSPosed and reboot, or uninstall the APK.

### Other targets

Any `intent:` URI written to `tap_app_quick_press_hold` is opened the same way, for example another app:

```sh
adb shell "settings put system tap_app_quick_press_hold 'intent:#Intent;action=android.intent.action.MAIN;category=android.intent.category.LAUNCHER;launchFlags=0x10000000;package=com.example.app;end'"
```

Choosing anything in Motorola's AI key menu overwrites this value.

## Troubleshooting

The module logs to the Vector/LSPosed log with the tag `AiKeyWallet`. At boot it writes one line:

- `Hooked …#doPressAction` — active.
- `… not found; module inactive.` — this firmware differs (for example after a Motorola update renamed something). The AI key then behaves as stock; nothing breaks.

Motorola's own handling shows in logcat under `MykeyGestureManager`:

```sh
adb logcat -s MykeyGestureManager
```

## Building

Needs a JDK 17+ and the Android SDK with build-tools and `platforms;android-37.0`:

```sh
python build.py
```

The script compiles the hook, runs the plain-JVM checks in `tests/`, builds and signs the APK and re-reads it to check the manifest, the Xposed metadata, the dex and the signature. The Xposed API jar is compile-only: it is downloaded once into `libs/`, checked against a fixed SHA-256 and never packed into the APK. The signing key is created in `keys/` on the first run; keep it, because Android only installs an update signed with the same key.

## License

MIT, see [LICENSE](LICENSE).
