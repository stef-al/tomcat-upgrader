package javax.mail;

public final class PasswordAuthentication {

    private final String user;
    private final String password;

    public PasswordAuthentication(String user, String password) {
        this.user = user;
        this.password = password;
    }

    public String getUserName() {
        return user;
    }

    public String getPassword() {
        return password;
    }
}
