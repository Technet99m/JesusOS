package org.jesusos.phoneagent;

import android.content.Context;
import android.net.LocalSocket;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import org.jesusos.assistant.Chats;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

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
                return shown.isEmpty() ? "{}" : new JSONObject(((Bundle) shown.get("ask")).values);
            case "owner":
                List<List<String>> chats = new ArrayList<>();
                for (int i = 2; i < words.length; i++) chats.add(List.of(words[i].split(",")));
                return Chats.owner(words[1], chats);
            case "limits":
                return LocalSocket.lastRead + " " + LocalSocket.lastWrite;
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
