package org.jesusos.phoneagent;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.Map;
import org.json.JSONObject;

/**
 * The phone's process. Standard input stands for the signed assistant, which Android lets call the
 * provider. The agent runtime has only the socket.
 */
final class Phone {
    public static void main(String[] args) throws Exception {
        new ActionsEndpoint(new Context()).start();
        Handler main = new Handler(Looper.getMainLooper());
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in));
        for (String line; (line = input.readLine()) != null; ) {
            String[] words = line.split(" ");
            main.post(() -> System.out.println("card " + card(words)));
        }
        System.exit(0);
    }

    private static Object card(String[] words) {
        switch (words[0]) {
            case "look":
                Bundle overview = new Bundle();
                Asks.describe(overview);
                Map<String, Object> shown = overview.values;
                return shown.isEmpty()
                        ? "{}"
                        : new JSONObject(((Bundle) shown.get("ask")).values);
            case "claim":
                return Asks.claim(words[1]);
            default:
                Bundle extras = new Bundle();
                extras.putString("seen", words[2]);
                extras.putString("answer", words[3]);
                return Asks.answer(words[1], extras);
        }
    }
}
