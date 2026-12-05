package az.millikart.txpg;

// Пароль не печатать: toString его прячет.
public record ProviderCredentials(String login, String password) {

    @Override
    public String toString() {
        return "ProviderCredentials[login=" + login + ", password=********]";
    }
}
