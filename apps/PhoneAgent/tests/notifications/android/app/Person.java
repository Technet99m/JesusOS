package android.app;

import android.os.Parcelable;

public final class Person implements Parcelable {
    private final String name, key;
    public String uri;

    public Person(String name, String key) {
        this.name = name;
        this.key = key;
    }

    public String getUri() {
        return uri;
    }

    public String getKey() {
        return key;
    }

    public CharSequence getName() {
        return name;
    }
}
