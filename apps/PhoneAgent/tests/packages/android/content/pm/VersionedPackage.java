package android.content.pm;

public class VersionedPackage {
    final String name;
    final long version;

    public VersionedPackage(String name, long version) {
        this.name = name;
        this.version = version;
    }
}
