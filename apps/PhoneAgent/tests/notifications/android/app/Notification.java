package android.app;

import android.net.Uri;
import android.os.Bundle;
import android.os.Parcelable;
import java.util.ArrayList;
import java.util.List;

public class Notification {
    public static final String EXTRA_CONVERSATION_TITLE = "conversation";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_SUB_TEXT = "sub";
    public static final String EXTRA_BIG_TEXT = "big";
    public static final String EXTRA_TEXT = "text";
    public static final String EXTRA_TEXT_LINES = "lines";
    public static final String EXTRA_MESSAGES = "messages";
    public static final String EXTRA_MESSAGING_PERSON = "user";
    public static final String EXTRA_IS_GROUP_CONVERSATION = "group";
    public static final int FLAG_ONGOING_EVENT = 0x2;
    public static final int FLAG_FOREGROUND_SERVICE = 0x40;
    public static final int FLAG_GROUP_SUMMARY = 0x200;
    public static final int VISIBILITY_PRIVATE = 0;
    public static final int VISIBILITY_SECRET = -1;
    public String category;
    public int flags, visibility = VISIBILITY_PRIVATE;
    public Bundle extras = new Bundle();
    public Action[] actions;
    public String shortcut;

    public String getShortcutId() {
        return shortcut;
    }

    public static class Action {
        public static final int SEMANTIC_ACTION_NONE = 0;
        public static final int SEMANTIC_ACTION_REPLY = 1;
        public final CharSequence title;
        public final PendingIntent actionIntent;
        private final int semantic;
        private final RemoteInput[] inputs;

        public Action(String title, PendingIntent intent, int semantic, RemoteInput... inputs) {
            this.title = title;
            this.actionIntent = intent;
            this.semantic = semantic;
            this.inputs = inputs;
        }

        public RemoteInput[] getRemoteInputs() {
            return inputs;
        }

        public int getSemanticAction() {
            return semantic;
        }
    }

    public static class MessagingStyle {
        public static final class Message implements Parcelable {
            private final String text;
            private final Person from;
            private final long time;

            public Message(String text, long time, String from) {
                this(text, time, from == null ? null : new Person(from, null));
            }

            public Message(String text, long time, Person from) {
                this.text = text;
                this.time = time;
                this.from = from;
            }

            public CharSequence getText() {
                return text;
            }

            public long getTimestamp() {
                return time;
            }

            public Person getSenderPerson() {
                return from;
            }

            public Uri getDataUri() {
                return text == null ? new Uri() : null;
            }

            public static List<Message> getMessagesFromBundleArray(Parcelable[] saved) {
                List<Message> out = new ArrayList<>();
                for (Parcelable one : saved) out.add((Message) one);
                return out;
            }
        }
    }
}
