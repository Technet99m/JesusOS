package org.jesusos.assistant;

import android.content.Context;
import android.content.SharedPreferences;

final class ModelPreferences {
    private ModelPreferences() {}

    private static SharedPreferences store(Context context) {
        return context.getSharedPreferences("scenario-models", Context.MODE_PRIVATE);
    }

    static ScenarioModels preferences(Context context) {
        return new ScenarioModels(key -> store(context).getString(key, ""));
    }

    static void save(
            Context context, ScenarioModels.Scenario scenario, String route, String value) {
        SharedPreferences.Editor edit = store(context).edit();
        String key = scenario.key(route);
        if (value.isEmpty()) edit.remove(key);
        else edit.putString(key, value);
        edit.apply();
    }
}
