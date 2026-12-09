package com.justmlc.aikeywallet;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.util.Log;

import java.lang.reflect.Method;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Lets a long press on the Motorola AI key open the Google Wallet pay screen.
 *
 * Motorola handles the AI key in system_server, in
 * com.motorola.server.policy.mykey.MykeyGestureManager#doPressAction(String, Boolean).
 * For "action_long_press" the stock code only launches an app on Japanese models
 * (isFuji() or isJapanCustom()); everywhere else it logs
 * "not Fuji and not JapanCustom" and returns. Qira, the other long-press choice,
 * is started by a different code path and is not affected by this module.
 *
 * This hook runs after doPressAction. When the long press came from the AI key,
 * the stock code did nothing (not a Japanese model) and the long-press setting
 * is "No action" (tap_app_quick_press_hold = 0), it opens the Wallet pay screen
 * through Motorola's own launchSpecialApp(), the same method the stock code uses
 * for single and double presses. An intent: URI written to
 * tap_app_quick_press_hold is launched the same way, so other targets work too.
 *
 * How long the key has to be held follows the "Press and hold duration" slider
 * in Motorola's AI key settings; see hookHoldDuration().
 *
 * On the lock screen the target is not opened straight away. Wallet would ask to
 * dismiss the keyguard itself, and ask again a second later; that second request
 * replaces the fingerprint prompt with the PIN screen before you can touch the
 * sensor. Instead the hook asks the window manager to dismiss the keyguard once,
 * waits for ACTION_USER_PRESENT (the user unlocked) and only then opens the
 * target. Screen off or 30 seconds without unlocking cancels it.
 *
 * Every lookup is done by name and checked first. If a Motorola update renames
 * anything, the module logs why and stays out of the way.
 */
public final class Hook implements IXposedHookLoadPackage {

    static final String TAG = "AiKeyWallet";

    private static final String MANAGER_CLASS =
            "com.motorola.server.policy.mykey.MykeyGestureManager";
    private static final String AI_KEY_RULE_CLASS =
            "com.motorola.server.policy.mykey.FwkKeyGestureHandler$AssistKeyRule";
    private static final String BASE_RULE_CLASS =
            "com.motorola.server.policy.mykey.FwkMotoSingleKeyGestureDetector$SingleKeyRule";
    private static final String POLICY_CLASS = "com.android.server.policy.WindowManagerPolicy";
    private static final String ACTION_LONG_PRESS = "action_long_press";
    private static final String SETTING_KEY = "tap_app_quick_press_hold";
    private static final String NO_ACTION = "0";
    private static final long UNLOCK_TIMEOUT_MS = 30_000;

    static final String WALLET_PACKAGE = "com.google.android.apps.walletnfcrel";

    /** Wallet's quick-pay screen: the default card over the current screen, ready to tap. */
    static final String WALLET_PAY_SCREEN =
            "intent:#Intent;action=com.google.android.apps.wallet.main.QUICKDRAW;"
                    + "launchFlags=0x10000000;package=" + WALLET_PACKAGE + ";end";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!"android".equals(lpparam.packageName)) {
            return;
        }
        Class<?> manager = XposedHelpers.findClassIfExists(MANAGER_CLASS, lpparam.classLoader);
        if (manager == null) {
            log("Motorola AI key handler not found; this firmware is not supported. Module inactive.");
            return;
        }
        for (String name : new String[] {"isFuji", "isJapanCustom"}) {
            if (XposedHelpers.findMethodExactIfExists(manager, name) == null) {
                log(MANAGER_CLASS + "#" + name + "() not found; module inactive.");
                return;
            }
        }
        for (String name : new String[] {"mLaunchQuickPressAH", "mContext"}) {
            if (XposedHelpers.findFieldIfExists(manager, name) == null) {
                log(MANAGER_CLASS + "." + name + " not found; module inactive.");
                return;
            }
        }
        Method doPressAction = XposedHelpers.findMethodExactIfExists(
                manager, "doPressAction", String.class, Boolean.class);
        if (doPressAction == null) {
            log(MANAGER_CLASS + "#doPressAction(String, Boolean) not found; module inactive.");
            return;
        }
        XposedBridge.hookMethod(doPressAction, new LongPressHook());
        log("Hooked " + MANAGER_CLASS + "#doPressAction. AI key long press with "
                + "\"No action\" opens the Wallet pay screen.");
        hookHoldDuration(lpparam.classLoader);
        hookGoingToSleep(lpparam.classLoader);
    }

    /**
     * Two detectors watch the AI key. Android's own (PhoneWindowManager.AssistKeyRule)
     * reads the "Press and hold duration" slider (quick_button_long_press_duration_ms,
     * kept in PhoneWindowManager.mLongPressOnAssistTimeoutMs), but never reports a
     * long press for this key. Motorola's (FwkKeyGestureHandler.AssistKeyRule), the
     * one that calls doPressAction("action_long_press"), always waits a fixed 600 ms.
     *
     * While press and hold opens one of this module's targets, Motorola's rule is
     * given the slider value as its long press timeout, so the slider sets how long
     * to hold. No timer is added; Motorola's own timer just gets the user's value.
     * Qira and every other stock choice keep Motorola's 600 ms. If anything is
     * missing, the stock 600 ms stays.
     */
    private static void hookHoldDuration(ClassLoader classLoader) {
        final Class<?> aiKeyRule = XposedHelpers.findClassIfExists(AI_KEY_RULE_CLASS, classLoader);
        Class<?> baseRule = XposedHelpers.findClassIfExists(BASE_RULE_CLASS, classLoader);
        Method timeout = baseRule == null ? null
                : XposedHelpers.findMethodExactIfExists(baseRule, "getLongPressTimeoutMs");
        HoldDuration.init(classLoader);
        if (aiKeyRule == null || timeout == null || !HoldDuration.available()) {
            log("Motorola's AI key long press rule not found; holding time stays at Motorola's default.");
            return;
        }
        XposedBridge.hookMethod(timeout, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!aiKeyRule.isInstance(param.thisObject)) {
                    return; // another key (PTT and so on)
                }
                try {
                    long slider = HoldDuration.forModuleTarget();
                    if (slider > 0) {
                        param.setResult(slider);
                    }
                } catch (Throwable t) {
                    log("Hold duration not applied: " + t);
                }
            }
        });
        log("Hooked " + BASE_RULE_CLASS + "#getLongPressTimeoutMs. With \"No action\", "
                + "the press and hold slider sets the AI key holding time.");
    }

    /** Reads the slider value from PhoneWindowManager, which keeps it up to date. */
    static final class HoldDuration {
        /** Motorola's slider runs from 250 to 1000 ms; anything far outside is not trusted. */
        static final long MIN_MS = 100;
        static final long MAX_MS = 5000;

        private static Class<?> localServices;
        private static Class<?> policyInterface;
        private static boolean warned;

        static void init(ClassLoader classLoader) {
            localServices = XposedHelpers.findClassIfExists("com.android.server.LocalServices", classLoader);
            policyInterface = XposedHelpers.findClassIfExists(POLICY_CLASS, classLoader);
        }

        static boolean available() {
            return localServices != null && policyInterface != null;
        }

        /**
         * Returns the slider value in ms when press and hold is set to a target of
         * this module, or 0 to keep Motorola's own timeout.
         */
        static long forModuleTarget() {
            Object policy = XposedHelpers.callStaticMethod(localServices, "getService", policyInterface);
            if (policy == null) {
                return 0;
            }
            Context context = (Context) XposedHelpers.getObjectField(policy, "mContext");
            String setting = android.provider.Settings.System.getString(context.getContentResolver(), SETTING_KEY);
            if (chooseTarget(setting) == null) {
                return 0; // Qira or another stock choice: leave Motorola's timing alone
            }
            return sane(XposedHelpers.getLongField(policy, "mLongPressOnAssistTimeoutMs"));
        }

        static boolean plausible(long ms) {
            return ms >= MIN_MS && ms <= MAX_MS;
        }

        /** Returns ms if it is a plausible slider value, else 0 (keep Motorola's default). */
        static long sane(long ms) {
            if (plausible(ms)) {
                return ms;
            }
            if (!warned) {
                warned = true;
                log("Unexpected press and hold duration " + ms + " ms; using Motorola's default.");
            }
            return 0;
        }
    }

    /**
     * ACTION_SCREEN_OFF arrives about a second after the power button press, so a
     * quick off-and-on could still show the card. PhoneWindowManager's
     * startedGoingToSleep runs at the press itself. Its signature differs between
     * Android versions, so every overload is hooked; if none exists the
     * ACTION_SCREEN_OFF receiver still closes the pay screen, just later.
     */
    private static void hookGoingToSleep(ClassLoader classLoader) {
        Class<?> policy = XposedHelpers.findClassIfExists(
                "com.android.server.policy.PhoneWindowManager", classLoader);
        int hooked = 0;
        if (policy != null) {
            for (Method m : policy.getDeclaredMethods()) {
                if ("startedGoingToSleep".equals(m.getName())) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            PayScreenCloser.onGoingToSleep();
                        }
                    });
                    hooked++;
                }
            }
        }
        if (hooked == 0) {
            log("PhoneWindowManager#startedGoingToSleep not found; closing the pay screen on screen off only.");
        }
    }

    private static final class LongPressHook extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            // Never let anything escape into the key handling of system_server.
            try {
                handle(param);
            } catch (Throwable t) {
                log("Long press not handled: " + t);
            }
        }

        private static void handle(MethodHookParam param) {
            if (!ACTION_LONG_PRESS.equals(param.args[0])) {
                return;
            }
            if (!Boolean.TRUE.equals(param.args[1])) {
                return; // not the AI key
            }
            Object manager = param.thisObject;
            // On Japanese models the stock code already launches the long-press app.
            if ((Boolean) XposedHelpers.callMethod(manager, "isFuji")
                    || (Boolean) XposedHelpers.callMethod(manager, "isJapanCustom")) {
                return;
            }
            Object setting = XposedHelpers.getObjectField(manager, "mLaunchQuickPressAH");
            String target = chooseTarget(setting instanceof String ? (String) setting : null);
            if (target == null) {
                return; // Qira or another stock choice: handled elsewhere
            }
            Context context = (Context) XposedHelpers.getObjectField(manager, "mContext");
            target = withFallback(context, target);
            if (isLocked(context) && UnlockWaiter.start(manager, context, target)) {
                return; // opened by UnlockWaiter after the unlock
            }
            launch(manager, context, target);
        }
    }

    /**
     * Returns the intent URI to open for the current long-press setting, or null
     * when the setting belongs to the stock code (for example Qira).
     */
    static String chooseTarget(String setting) {
        if (setting == null || setting.isEmpty() || NO_ACTION.equals(setting)) {
            return WALLET_PAY_SCREEN;
        }
        if (setting.startsWith("intent:")) {
            return setting;
        }
        return null;
    }

    /**
     * If the Wallet pay screen cannot be resolved (an older or newer Wallet
     * without it), opens the Wallet app instead. Other targets are left alone;
     * Motorola shows its own "app missing" dialog for those.
     */
    private static String withFallback(Context context, String target) {
        if (!WALLET_PAY_SCREEN.equals(target) || context == null) {
            return target;
        }
        PackageManager pm = context.getPackageManager();
        try {
            if (pm.resolveActivity(Intent.parseUri(target, Intent.URI_INTENT_SCHEME), 0) != null) {
                return target;
            }
        } catch (Exception e) {
            log("Wallet pay screen check failed: " + e);
        }
        Intent app = pm.getLaunchIntentForPackage(WALLET_PACKAGE);
        if (app != null) {
            log("Wallet pay screen not available; opening the Wallet app instead.");
            app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return app.toUri(Intent.URI_INTENT_SCHEME);
        }
        return target;
    }

    private static boolean isLocked(Context context) {
        if (context == null) {
            return false;
        }
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        return keyguard != null && keyguard.isKeyguardLocked();
    }

    static void launch(Object manager, Context context, String target) {
        if (context != null && target.contains(WALLET_PACKAGE)) {
            PayScreenCloser.arm(context);
        }
        Method stock = XposedHelpers.findMethodExactIfExists(
                manager.getClass(), "launchSpecialApp", String.class, String.class);
        if (stock != null) {
            XposedHelpers.callMethod(manager, "launchSpecialApp", target, SETTING_KEY);
            return;
        }
        // launchSpecialApp() is gone in this firmware: start the activity directly.
        if (context == null) {
            log("launchSpecialApp() and mContext missing; cannot launch.");
            return;
        }
        try {
            Intent intent = Intent.parseUri(target, Intent.URI_INTENT_SCHEME);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            UserHandle current = (UserHandle) XposedHelpers.getStaticObjectField(UserHandle.class, "CURRENT");
            XposedHelpers.callMethod(context, "startActivityAsUser", intent, current);
        } catch (Exception e) {
            log("Launch failed: " + e);
        }
    }

    /**
     * Shows the normal unlock prompt once and opens the target after the user
     * unlocked. At most one wait is pending; another long press while waiting
     * only shows the prompt again.
     */
    private static final class UnlockWaiter extends BroadcastReceiver {

        private static UnlockWaiter pending;

        private final Object manager;
        private final Context context;
        private final String target;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Runnable timeout = new Runnable() {
            @Override
            public void run() {
                log("No unlock within " + (UNLOCK_TIMEOUT_MS / 1000) + " s; not opening the target.");
                finish();
            }
        };

        private UnlockWaiter(Object manager, Context context, String target) {
            this.manager = manager;
            this.context = context;
            this.target = target;
        }

        /** Returns false if the keyguard cannot be dismissed this way; the caller then launches directly. */
        static boolean start(Object manager, Context context, String target) {
            if (pending != null) {
                return requestDismiss(); // already waiting: just bring the prompt back
            }
            UnlockWaiter waiter = new UnlockWaiter(manager, context, target);
            IntentFilter filter = new IntentFilter(Intent.ACTION_USER_PRESENT);
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            context.registerReceiver(waiter, filter, null, waiter.handler);
            pending = waiter;
            if (!requestDismiss()) {
                waiter.finish();
                return false;
            }
            waiter.handler.postDelayed(waiter.timeout, UNLOCK_TIMEOUT_MS);
            return true;
        }

        @Override
        public void onReceive(Context ignored, Intent intent) {
            if (Intent.ACTION_USER_PRESENT.equals(intent.getAction())) {
                finish();
                launch(manager, context, target);
            } else {
                finish(); // screen off: the user gave up
            }
        }

        private void finish() {
            handler.removeCallbacks(timeout);
            if (pending == this) {
                pending = null;
            }
            try {
                context.unregisterReceiver(this);
            } catch (IllegalArgumentException alreadyGone) {
                // nothing to do
            }
        }

        /** Asks the window manager to show the unlock prompt (IWindowManager#dismissKeyguard). */
        private static boolean requestDismiss() {
            try {
                Object wm = XposedHelpers.callStaticMethod(
                        Class.forName("android.view.WindowManagerGlobal"), "getWindowManagerService");
                for (Method m : wm.getClass().getMethods()) {
                    if ("dismissKeyguard".equals(m.getName()) && m.getParameterTypes().length == 2) {
                        m.invoke(wm, null, null);
                        return true;
                    }
                }
                log("IWindowManager#dismissKeyguard not found.");
            } catch (Throwable t) {
                log("Could not show the unlock prompt: " + t);
            }
            return false;
        }
    }

    /**
     * Wallet's pay screen is allowed over the lock screen. Left open, it shows the
     * card again the moment the screen comes back on, without an unlock. After the
     * hook opened it, the first power-off press (startedGoingToSleep, or
     * ACTION_SCREEN_OFF as a fallback) sends the phone to the home screen if
     * the pay screen is still on top, so turning the screen back on shows the lock
     * screen. Wallet opened any other way is not touched.
     */
    private static final class PayScreenCloser extends BroadcastReceiver {

        private static final String PAY_SCREEN_ACTIVITY = "PresentationModeActivity";
        private static final long ARMED_MS = 10 * 60_000;
        private static PayScreenCloser armed;

        private final Context context;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Runnable expire = new Runnable() {
            @Override
            public void run() {
                disarm();
            }
        };

        private PayScreenCloser(Context context) {
            this.context = context;
        }

        static void arm(Context context) {
            if (armed != null) {
                armed.disarm();
            }
            PayScreenCloser closer = new PayScreenCloser(context);
            context.registerReceiver(closer, new IntentFilter(Intent.ACTION_SCREEN_OFF), null, closer.handler);
            closer.handler.postDelayed(closer.expire, ARMED_MS);
            armed = closer;
        }

        /** Called from PhoneWindowManager#startedGoingToSleep, on whatever thread that runs. */
        static void onGoingToSleep() {
            final PayScreenCloser closer = armed;
            if (closer == null) {
                return;
            }
            closer.handler.postAtFrontOfQueue(new Runnable() {
                @Override
                public void run() {
                    if (armed == closer) {
                        closer.closeIfOnTop();
                    }
                }
            });
        }

        @Override
        public void onReceive(Context ignored, Intent intent) {
            closeIfOnTop(); // fallback when startedGoingToSleep could not be hooked
        }

        private void closeIfOnTop() {
            disarm();
            try {
                if (payScreenOnTop()) {
                    // No transition: the screen is already dimming, a home animation on top looks broken.
                    Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                    android.os.Bundle noAnimation =
                            android.app.ActivityOptions.makeCustomAnimation(context, 0, 0).toBundle();
                    UserHandle current = (UserHandle) XposedHelpers.getStaticObjectField(UserHandle.class, "CURRENT");
                    XposedHelpers.callMethod(context, "startActivityAsUser", home, noAnimation, current);
                }
            } catch (Throwable t) {
                log("Could not close the pay screen on screen off: " + t);
            }
        }

        @SuppressWarnings("deprecation")
        private boolean payScreenOnTop() {
            android.app.ActivityManager am = context.getSystemService(android.app.ActivityManager.class);
            if (am == null) {
                return false;
            }
            java.util.List<android.app.ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(1);
            if (tasks == null || tasks.isEmpty() || tasks.get(0).topActivity == null) {
                return false;
            }
            android.content.ComponentName top = tasks.get(0).topActivity;
            return WALLET_PACKAGE.equals(top.getPackageName())
                    && top.getClassName().endsWith(PAY_SCREEN_ACTIVITY);
        }

        private void disarm() {
            handler.removeCallbacks(expire);
            if (armed == this) {
                armed = null;
            }
            try {
                context.unregisterReceiver(this);
            } catch (IllegalArgumentException alreadyGone) {
                // nothing to do
            }
        }
    }

    static void log(String message) {
        Log.i(TAG, message);
        XposedBridge.log(TAG + ": " + message);
    }
}
