package org.jesusos.assistant.fixture.linked;

/**
 * A host and project the user chose. Both stable IDs are required and nothing supplies a default.
 */
public final class Destination {
    public final String environmentId;
    public final String projectId;

    public Destination(String environmentId, String projectId) {
        this.environmentId = id(environmentId);
        this.projectId = id(projectId);
    }

    static String id(String value) {
        if (value == null || !value.matches("[\\x21-\\x7e]{1,256}")) {
            throw new IllegalArgumentException("Choose an explicit host and project");
        }
        return value;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Destination
                && environmentId.equals(((Destination) other).environmentId)
                && projectId.equals(((Destination) other).projectId);
    }

    @Override
    public int hashCode() {
        return 31 * environmentId.hashCode() + projectId.hashCode();
    }
}
