# Changelog

## 1.0

- First release: holding the AI key with its press and hold action set to "No action" opens the Google Wallet pay screen.
- On the lock screen it asks for the unlock once and opens the pay screen after you unlocked, instead of letting Wallet ask twice and jump to the PIN screen.
- Pressing the power button closes the pay screen it opened (no animation), so the card does not reappear over the lock screen.
- Launches through Motorola's own `launchSpecialApp()`, the same path the stock code uses for single and double presses.
- Falls back to the Wallet app if the pay screen is missing, and to a direct start if `launchSpecialApp()` is missing.
- Leaves Qira and every other stock choice alone, and does nothing extra on Japanese models where the stock code already launches apps on long press.
- Checks every Motorola class, method and field it uses at boot; if one is gone after an update it logs why and stays inactive.
