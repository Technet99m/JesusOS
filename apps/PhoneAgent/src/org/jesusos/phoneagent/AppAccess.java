package org.jesusos.phoneagent;

import android.content.Context;
import android.content.pm.PackageManager;

import org.json.JSONObject;

/** Changes which apps Phone Use may open, as on the App access page. Always asks the user. */
final class AppAccess implements DeviceAction {
    private final Context context;

    AppAccess(Context context) {
        this.context = context;
    }

    @Override
    public String about() {
        return "Let Phone Use open an app, or exclude it. Arguments: app, a package name, and"
                + " allowed, true or false. Only if the user asks for it. unsupported means that"
                + " Phone Use can never open this app. unchanged means it is already so.";
    }

    @Override
    public Plan plan(JSONObject args) throws Refusal {
        Object name = args.opt("app"), allowed = args.opt("allowed");
        if (args.length() != 2 || !(name instanceof String) || !(allowed instanceof Boolean))
            throw new Refusal("invalid");
        String app = (String) name;
        boolean allow = (Boolean) allowed;
        String label = AppCatalog.listAll(context).get(app);
        if (label == null) throw new Refusal("unsupported");
        if (AppExclusions.denied(context, app) != allow) throw new Refusal("unchanged");
        int uid;
        try {
            uid = context.getPackageManager().getPackageUid(app, 0);
        } catch (PackageManager.NameNotFoundException removed) {
            throw new Refusal("unsupported");
        }
        return Plan.ask(
                        AskFirst.ACCESS,
                        allow ? "Let Phone Use open this app?" : "Exclude this app from Phone Use?",
                        allow
                                ? "Agents can then open it, read its screen and act in it during a"
                                        + " Phone Use task. With notification access they can also"
                                        + " read its notifications."
                                : "Agents can no longer open it with Phone Use or read its"
                                        + " notifications. Those kept so far are erased.",
                        label + " · " + app,
                        gone -> {
                            if (!AppExclusions.setDenied(context, app, !allow))
                                throw new IllegalStateException();
                            return new JSONObject().put("app", app).put("allowed", allow);
                        })
                .bind(uid);
    }
}
