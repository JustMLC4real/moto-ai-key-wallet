package com.justmlc.aikeywallet;

/** Plain JVM checks for the setting-to-target rules. Run by build.py; no Android device needed. */
public final class ChooseTargetTest {

    private static int failures;

    public static void main(String[] args) {
        // "No action" in the AI key menu, and values that mean the same.
        expect("0", Hook.WALLET_PAY_SCREEN);
        expect("", Hook.WALLET_PAY_SCREEN);
        expect(null, Hook.WALLET_PAY_SCREEN);

        // Motorola's own choices are numbers; those stay with the stock code.
        expect("105", null); // Qira
        expect("104", null); // Lens
        expect("102", null); // Moto AI
        expect("11", null);

        // A custom intent URI written to the setting is launched as is.
        String custom = "intent:#Intent;action=android.intent.action.MAIN;package=com.example;end";
        expect(custom, custom);

        // Anything else is left alone.
        expect("garbage", null);

        if (!Hook.WALLET_PAY_SCREEN.contains("com.google.android.apps.wallet.main.QUICKDRAW")
                || !Hook.WALLET_PAY_SCREEN.contains("package=" + Hook.WALLET_PACKAGE)) {
            fail("WALLET_PAY_SCREEN does not point at Wallet's QUICKDRAW screen");
        }

        // Hold duration: the slider's 250 to 1000 ms are used, nonsense is not.
        for (long ms : new long[] {250, 500, 1000}) {
            if (!Hook.HoldDuration.plausible(ms)) {
                fail("slider value " + ms + " ms rejected");
            }
        }
        for (long ms : new long[] {0, -1, 50, 60_000}) {
            if (Hook.HoldDuration.plausible(ms)) {
                fail("implausible hold duration " + ms + " ms accepted");
            }
        }

        if (failures > 0) {
            System.out.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("ChooseTargetTest: all checks passed");
    }

    private static void expect(String setting, String expected) {
        String actual = Hook.chooseTarget(setting);
        boolean same = expected == null ? actual == null : expected.equals(actual);
        if (!same) {
            fail("chooseTarget(" + quote(setting) + ") = " + quote(actual) + ", expected " + quote(expected));
        }
    }

    private static String quote(String s) {
        return s == null ? "null" : "\"" + s + "\"";
    }

    private static void fail(String message) {
        failures++;
        System.out.println("FAIL: " + message);
    }
}
