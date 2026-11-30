package javax.mail;

import java.util.Properties;

/** Minimal stand-in for JavaMail 1.4.7, enough for Tomcat's MailSessionFactory. */
public final class Session {

    private final Properties props;

    private Session(Properties props) {
        this.props = props;
    }

    public static Session getInstance(Properties props, Authenticator authenticator) {
        return new Session(props);
    }

    public Properties getProperties() {
        return props;
    }
}
