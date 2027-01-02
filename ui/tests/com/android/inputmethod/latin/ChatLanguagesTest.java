/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.inputmethod.latin;

import java.util.Set;

/** The language of each chat, without a phone: a user moves between fields and switches. */
public final class ChatLanguagesTest {
    private static final int EN = 11, UK = -22, DE = 33;
    private static final Set<Integer> BOTH = Set.of(EN, UK);

    private ChatLanguages languages = new ChatLanguages(null);
    private Set<Integer> enabled = BOTH;
    private int current = EN;
    private long now = 1000;

    public static void main(String[] args) {
        new ChatLanguagesTest().remembersEachChat();
        new ChatLanguagesTest().appsWithoutChats();
        new ChatLanguagesTest().hints();
        new ChatLanguagesTest().systemReports();
        new ChatLanguagesTest().removedLanguage();
        new ChatLanguagesTest().privateFields();
        new ChatLanguagesTest().storage();
        System.out.println("language per chat: ok");
    }

    private void remembersEachChat() {
        open("anna", EN);
        globe(UK);
        open("anna", UK); // Sending a message starts the same field again.
        open(null, EN);
        open("bob", EN);
        open("anna", UK);
        open("bob", EN);
        // A new chat follows the general language, until the user switches there.
        open(null, EN);
        globe(UK);
        open("bob", UK);
        open("anna", UK);
        globe(EN);
        open(null, UK);
        open("anna", EN);
    }

    private void appsWithoutChats() {
        open(null, EN);
        globe(UK);
        open(null, UK);
        open(null, UK);
        globe(EN);
        open(null, EN);
    }

    private void hints() {
        openWithHint(null, UK, UK);
        open(null, EN); // A hint does not change the general language.
        openWithHint("anna", UK, UK);
        globe(EN);
        openWithHint("anna", UK, EN); // The user's choice beats the hint.
        openWithHint("bob", DE, EN); // Not enabled.
    }

    private void systemReports() {
        open("anna", EN);
        picker(UK);
        open("bob", EN);
        open("anna", UK);

        // Two automatic switches, of which the system reports only the second.
        languages.onAutomaticSwitch(EN, now);
        languages.onAutomaticSwitch(UK, now);
        report(UK, false);
        open("anna", UK);

        // A refused switch or a lost report does not hide a later choice.
        languages.onAutomaticSwitch(EN, now);
        languages.onAutomaticSwitchFailed(UK);
        picker(EN);
        open("anna", EN);
        languages.onAutomaticSwitch(UK, now);
        now += ChatLanguages.REPORT_TIMEOUT_MILLIS + 1;
        report(UK, false);
        open("anna", EN);

        // The field starts again before the report arrives.
        current = UK;
        open("anna", UK);
        report(UK, false);
        open("bob", EN);

        // A new process is told the language in use. That is not a choice.
        open("anna", UK);
        languages = new ChatLanguages(languages.save());
        report(UK, false);
        open("anna", UK);
        report(UK, false);
        open(null, EN);
    }

    private void removedLanguage() {
        open("anna", EN);
        globe(UK);
        enabled = Set.of(EN);
        open("anna", EN);
        enabled = BOTH;
        open("anna", UK);
        open(null, EN);
        globe(UK);
        enabled = Set.of(EN, DE);
        current = DE; // The system picked another language.
        open(null, DE);
    }

    private void privateFields() {
        open("anna", EN);
        int wanted = languages.onStart("secret", false, ChatLanguages.NONE, current, enabled);
        expect(ChatLanguages.NONE, wanted);
        globe(UK);
        expect(false, languages.save().contains("secret"));
        open(null, EN);
        expect(UK, languages.onStart("secret", false, ChatLanguages.NONE, current, enabled));
    }

    private void storage() {
        open("anna", EN);
        globe(UK);
        for (int i = 0; i < ChatLanguages.MAX_CHATS - 1; i++) {
            open("chat" + i, EN);
            picker(UK);
        }
        open("anna", UK); // Used now, so "chat0" is the oldest.
        open("new", EN);
        picker(UK);
        languages = new ChatLanguages(languages.save());
        open("anna", UK);
        open("chat0", EN);
        open("chat1", UK);
        expect(ChatLanguages.MAX_CHATS + 1, languages.save().split("\n").length);

        languages = new ChatLanguages("broken\nx y\n" + UK + " anna\n99999999999 bob\n\n");
        current = EN;
        open("anna", UK);
    }

    private void open(String chat, int expected) {
        openWithHint(chat, ChatLanguages.NONE, expected);
    }

    private void openWithHint(String chat, int hint, int expected) {
        int wanted = languages.onStart(chat, true, hint, current, enabled);
        if (wanted != ChatLanguages.NONE) {
            languages.onAutomaticSwitch(wanted, now);
            current = wanted;
            report(wanted, false);
        }
        expect(expected, current);
        expect(ChatLanguages.NONE, languages.onStart(chat, true, hint, current, enabled));
    }

    private void globe(int language) {
        current = language;
        languages.onGlobe(language, now);
        expect(true, languages.takeChanged());
        report(language, false);
    }

    private void picker(int language) {
        current = language;
        report(language, true);
    }

    private void report(int language, boolean choice) {
        languages.takeChanged();
        languages.onReport(language, now);
        expect(choice, languages.takeChanged());
    }

    private static void expect(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError(actual + ", not " + expected);
    }
}
