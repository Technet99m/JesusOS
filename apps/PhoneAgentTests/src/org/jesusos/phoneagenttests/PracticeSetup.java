package org.jesusos.phoneagenttests;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Bundle;

import java.util.Set;

/** Runs inside Phone Practice and seeds its next launch. It never learns the expected note. */
public final class PracticeSetup extends Instrumentation {
    private Bundle arguments;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        this.arguments = arguments == null ? Bundle.EMPTY : arguments;
        start();
    }

    @Override
    public void onStart() {
        boolean saved = false;
        try {
            saved = seed(arguments.getString("mode", ""), arguments.getString("target", ""));
        } catch (RuntimeException e) {
            // Report only the fixed result below.
        }
        Bundle result = new Bundle();
        result.putString("result", saved ? "PASS" : "FAIL");
        result.putString(saved ? "passed" : "failed", "seed");
        finish(saved ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }

    private boolean seed(String mode, String target) {
        Context practice = getTargetContext();
        return PhoneAgentTests.PRACTICE.equals(practice.getPackageName())
                && (practice.getApplicationInfo().flags & ApplicationInfo.FLAG_TEST_ONLY) != 0
                && Set.of("semantic", "visual", "secure", "dialog").contains(mode)
                && target.matches(PhoneAgentTests.CODE)
                && practice.getSharedPreferences("seed", Context.MODE_PRIVATE)
                        .edit()
                        .clear()
                        .putString("mode", mode)
                        .putString("target", target)
                        .commit();
    }
}
