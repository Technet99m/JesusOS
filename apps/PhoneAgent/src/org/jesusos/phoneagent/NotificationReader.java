package org.jesusos.phoneagent;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Person;
import android.app.RemoteInput;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.StatusBarNotification;
import java.util.HashSet;
import java.util.Set;

/** Takes the text and the reply out of a notification. Anything in it can be wrong or hostile. */
final class NotificationReader {
    private static final int MAX_LABEL = 40;

    /** The one place in a notification that accepts a typed answer. */
    static final class Reply {
        final PendingIntent intent;
        final RemoteInput input;
        final int index;

        /** The name of the button, as the user sees it. */
        final String label;

        private final String name; // All of it, as the app wrote it.

        private Reply(PendingIntent intent, RemoteInput input, int index, String name) {
            this.intent = intent;
            this.input = input;
            this.index = index;
            this.name = name;
            label = NotificationNote.name(name, MAX_LABEL);
        }

        /** The user can read the whole name. */
        private boolean named() {
            return !label.isEmpty() && NotificationNote.whole(name, MAX_LABEL);
        }

        /** All of it that the app can change, also what is too long to show. */
        String facts() {
            String key = text(input.getResultKey());
            return index + " " + key.length() + " " + key + " " + name;
        }
    }

    private NotificationReader() {}

    static NotificationNote note(StatusBarNotification posted, String label) {
        Notification notification = posted.getNotification();
        NotificationNote.Draft draft = new NotificationNote.Draft();
        draft.key = posted.getKey();
        draft.app = posted.getPackageName();
        draft.uid = posted.getUid();
        draft.label = label;
        draft.time = posted.getPostTime();
        draft.category = text(notification.category);
        draft.group = posted.getGroupKey();
        draft.summary = (notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0;
        draft.ongoing =
                (notification.flags
                                & (Notification.FLAG_ONGOING_EVENT
                                        | Notification.FLAG_FOREGROUND_SERVICE))
                        != 0;
        draft.secret = notification.visibility == Notification.VISIBILITY_SECRET;
        Bundle extras = notification.extras;
        String conversation = text(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
        draft.title =
                conversation.isEmpty()
                        ? text(extras.getCharSequence(Notification.EXTRA_TITLE))
                        : conversation;
        draft.detail = text(extras.getCharSequence(Notification.EXTRA_SUB_TEXT));
        draft.text = text(extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        if (draft.text.isEmpty()) draft.text = lines(extras);
        if (draft.text.isEmpty())
            draft.text = text(extras.getCharSequence(Notification.EXTRA_TEXT));
        identify(draft, "shortcut", notification.getShortcutId());
        boolean writer = messages(extras, draft);
        if (extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)) draft.groupChat = true;
        // Without a name for the chat, the title is the last writer. That is who gets the reply
        // only if nobody else is in it.
        draft.titled =
                !conversation.isEmpty()
                        || !draft.groupChat && (draft.messages.isEmpty() || writer);
        Reply reply = reply(posted);
        draft.reply = reply == null ? null : reply.facts();
        return new NotificationNote(draft);
    }

    /**
     * Null unless exactly one button is a reply and would hand its text to the app that posted the
     * notification. A text field can also be for a note or a search, so the app has to mark the
     * reply. Older apps don't. For them it must be the only text field of a conversation, without
     * any other meaning, and have a name that the user can read in full. A button that opens a
     * screen isn't used, because this runs in the background.
     */
    static Reply reply(StatusBarNotification posted) {
        Notification.Action[] actions = posted.getNotification().actions;
        if (actions == null) return null;
        Reply unmarked = null, marked = null;
        int all = 0, replies = 0;
        for (int i = 0; i < actions.length; i++) {
            if (actions[i] == null) continue;
            RemoteInput[] inputs = actions[i].getRemoteInputs();
            if (inputs == null || inputs.length == 0) continue;
            Reply found =
                    inputs.length == 1
                                    && inputs[0].getAllowFreeFormInput()
                                    && usable(actions[i].actionIntent, posted)
                            ? new Reply(
                                    actions[i].actionIntent,
                                    inputs[0],
                                    i,
                                    text(actions[i].title))
                            : null;
            all++;
            int meaning = actions[i].getSemanticAction();
            if (meaning == Notification.Action.SEMANTIC_ACTION_REPLY) {
                replies++;
                marked = found;
            } else if (meaning == Notification.Action.SEMANTIC_ACTION_NONE) {
                unmarked = found;
            }
        }
        if (replies > 0) return replies == 1 ? marked : null;
        return all == 1
                        && unmarked != null
                        && unmarked.named()
                        && conversation(posted.getNotification())
                ? unmarked
                : null;
    }

    /**
     * Where the buttons of a notification lead, also those that nobody can answer with. A reply
     * that leads to one of these isn't only for the one who would be shown.
     */
    static Set<PendingIntent> places(StatusBarNotification posted) {
        Set<PendingIntent> places = new HashSet<>();
        Notification.Action[] actions = posted.getNotification().actions;
        if (actions == null) return places;
        for (Notification.Action action : actions)
            if (action != null && action.actionIntent != null) places.add(action.actionIntent);
        return places;
    }

    /** It has the messages of a chat. A category says less, as reminders use it too. */
    private static boolean conversation(Notification notification) {
        Parcelable[] messages =
                notification.extras.getParcelableArray(
                        Notification.EXTRA_MESSAGES, Parcelable.class);
        return messages != null && messages.length > 0;
    }

    private static boolean usable(PendingIntent intent, StatusBarNotification posted) {
        return intent != null
                && posted.getPackageName().equals(intent.getCreatorPackage())
                && posted.getUid() == intent.getCreatorUid()
                // The text is added to the intent, which an immutable one would drop silently.
                && !intent.isImmutable()
                && !intent.isActivity();
    }

    private static String lines(Bundle extras) {
        CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (lines == null) return "";
        StringBuilder out = new StringBuilder();
        for (CharSequence line : lines) out.append(text(line)).append('\n');
        return out.toString().trim();
    }

    /**
     * Returns whether the title is somebody who wrote to the owner. Android uses the owner's name
     * if the writers have none.
     */
    private static boolean messages(Bundle extras, NotificationNote.Draft into) {
        Parcelable[] saved =
                extras.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
        if (saved == null) return false;
        Person owner = extras.getParcelable(Notification.EXTRA_MESSAGING_PERSON, Person.class);
        Set<String> people = new HashSet<>();
        boolean title = false;
        for (Notification.MessagingStyle.Message message :
                Notification.MessagingStyle.Message.getMessagesFromBundleArray(saved)) {
            Person sender = message.getSenderPerson();
            String text = text(message.getText());
            // Only that there is a picture or file, never its address.
            if (message.getDataUri() != null) text = (text + " [attachment]").trim();
            String name = sender == null ? "" : text(sender.getName());
            if (sender != null) {
                people.add(person(sender));
                identify(into, "key", sender.getKey());
                identify(into, "uri", sender.getUri());
                title |= name.equals(into.title) && !same(sender, owner);
            }
            into.messages.add(
                    new NotificationNote.Message(
                            name, text, message.getTimestamp(), sender == null));
        }
        // Some apps show several people without calling it a group.
        into.groupChat = people.size() > 1;
        return title;
    }

    /**
     * The best that the app gives to tell people apart. A name can change or belong to two people,
     * so it is the last choice. Somebody with a key in one message and none in another counts
     * twice, which only means that there is no reply.
     */
    private static String person(Person person) {
        if (known(person.getKey())) return "key " + person.getKey();
        if (known(person.getUri())) return "uri " + person.getUri();
        return "name " + text(person.getName());
    }

    /** Compares the best that both have. */
    private static boolean same(Person sender, Person owner) {
        if (owner == null) return false;
        if (known(sender.getKey()) && known(owner.getKey()))
            return sender.getKey().equals(owner.getKey());
        if (known(sender.getUri()) && known(owner.getUri()))
            return sender.getUri().equals(owner.getUri());
        return text(sender.getName()).equals(text(owner.getName()));
    }

    private static boolean known(String id) {
        return id != null && !id.isBlank();
    }

    private static void identify(NotificationNote.Draft into, String kind, String id) {
        into.identity.add(id == null ? "no " + kind : kind + " " + id);
    }

    private static String text(CharSequence value) {
        return value == null ? "" : value.toString();
    }
}
