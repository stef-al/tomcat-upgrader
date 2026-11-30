package io.github.tomcatupgrader;

/** Tool version and the newest Tomcat versions known to this build. */
public final class Version {

    public static final String VERSION = "1.0.0";

    /** Newest releases known when this build was made (bundled stock configuration goes up to these). */
    public static final String KNOWN_LATEST_9 = "9.0.124";
    public static final String KNOWN_LATEST_101 = "10.1.62";
    public static final String KNOWN_LATEST_11 = "11.0.29";

    private Version() {
    }
}
