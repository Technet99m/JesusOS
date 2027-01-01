package android.app;

public final class Person {
    private final String name, key;

    public Person(String name, String key) {
        this.name = name;
        this.key = key;
    }

    public String getKey() {
        return key;
    }

    public CharSequence getName() {
        return name;
    }
}
