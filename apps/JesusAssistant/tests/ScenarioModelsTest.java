package org.jesusos.assistant;

import java.util.HashMap;
import java.util.Map;
import org.jesusos.assistant.ScenarioModels.Scenario;

public final class ScenarioModelsTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) {
        Map<String, String> saved = new HashMap<>();
        ScenarioModels first = new ScenarioModels(key -> saved.getOrDefault(key, ""));
        check(first.selection(true, false, "", "").isEmpty());
        check(first.selection(true, true, "", "").isEmpty());
        String fast = ScenarioModels.encode("local-one", "fast");
        String vision = ScenarioModels.encode("local-two", "a/vision:2");
        saved.put(Scenario.OVERLAY.key(""), fast);
        saved.put(Scenario.CAMERA.key(""), vision);
        saved.put(Scenario.OVERLAY.key("peer"), vision);
        saved.put(Scenario.SUMMARIES.key(""), vision);
        ScenarioModels restored = new ScenarioModels(key -> saved.getOrDefault(key, ""));
        String overlay = restored.selection(true, false, "", "");
        check(overlay.equals(fast));
        String camera = restored.selection(true, true, "", overlay);
        check(camera.equals(vision) && !camera.equals(overlay));
        check(restored.selection(true, false, "", camera).equals(fast));
        check(restored.selection(true, false, "peer", "").equals(vision));
        check(restored.selection(true, false, "repaired", "").isEmpty());
        saved.remove(Scenario.CAMERA.key(""));
        check(restored.selection(false, false, "", camera).equals(vision));
        check(restored.selection(true, true, "", overlay).isEmpty());
        check(ScenarioModels.label(vision).equals("a/vision:2 · local-two"));
        check(ScenarioModels.base("").isEmpty() && ScenarioModels.effort("").isEmpty());
        check(ScenarioModels.base(fast).equals(fast) && ScenarioModels.effort(fast).isEmpty());
        check(ScenarioModels.encode("local-one", "fast", "").equals(fast));
        String low = ScenarioModels.encode("local-one", "fast", "low");
        String high = ScenarioModels.encode("local-one", "fast", "high");
        check(ScenarioModels.base(low).equals(fast) && ScenarioModels.effort(low).equals("low"));
        check(ScenarioModels.label(high).equals("fast · local-one · high"));
        saved.put(Scenario.OVERLAY.key(""), low);
        saved.put(Scenario.CAMERA.key(""), high);
        ScenarioModels next = new ScenarioModels(key -> saved.getOrDefault(key, ""));
        check(next.selection(true, true, "", low).equals(high));
        check(next.selection(true, false, "", high).equals(low));
        check(next.selection(false, false, "", high).equals(high));
        check(next.selection(true, false, "peer", low).equals(vision));
        LiveReplyState shared = new LiveReplyState("studio", "thread");
        shared.attached("turn", "message", false, "peer");
        check(!shared.local && shared.messageId.equals("message"));
        check(next.selection(true, false, shared.route, shared.selection).equals(vision));
        check(next.selection(false, false, shared.route, shared.selection).isEmpty());
        LiveReplyState phone = new LiveReplyState("this-device", "thread");
        phone.attached("turn", "message", true, "");
        check(phone.local && next.selection(true, false, phone.route, phone.selection).equals(low));
        try {
            ScenarioModels.encode("local-one", "fast", "high|bad");
            throw new AssertionError();
        } catch (IllegalArgumentException expected) {
        }
        try {
            ScenarioModels.encode("unsafe|id", "model");
            throw new AssertionError();
        } catch (IllegalArgumentException expected) {
        }
    }
}
