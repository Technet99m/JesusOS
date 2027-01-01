package android.app;

public final class Person {
    private final String name;

    public Person(String name) {
        this.name = name;
    }

    public CharSequence getName() {
        return name;
    }
}
