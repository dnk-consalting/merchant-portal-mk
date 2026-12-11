package az.millikart.auth.dto;

// Секрет отдаётся один раз — при выпуске и при замене; в базе только его хэш.
public record ApiClientSecretResponse(ApiClientResponse client, String clientSecret) {

    @Override
    public String toString() {
        return "ApiClientSecretResponse[client=" + client + ", clientSecret=***]";
    }
}
