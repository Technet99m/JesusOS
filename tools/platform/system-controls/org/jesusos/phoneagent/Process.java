package org.jesusos.phoneagent;

/** What Android does for a persistent app after the first unlock. No activity or service. */
final class Process {
    public static void main(String[] args) {
        new PhoneAgentApp().onCreate();
    }
}
