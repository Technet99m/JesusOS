package org.jesusos.phoneagent;

/**
 * An action did not happen and nothing was changed. The code is a word such as "locked", because
 * it goes to the model and must not carry any app text.
 */
final class Refusal extends Exception {
    private static final long serialVersionUID = 1;
    final String code;

    Refusal(String code) {
        super(code, null, false, false);
        if (!code.matches("[a-z_]{1,20}")) throw new IllegalArgumentException("code");
        this.code = code;
    }
}
