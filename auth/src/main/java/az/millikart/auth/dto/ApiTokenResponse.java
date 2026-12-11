package az.millikart.auth.dto;

public record ApiTokenResponse(String token, String tokenType, long expiresIn) {

    @Override
    public String toString() {
        return "ApiTokenResponse[token=***, tokenType=" + tokenType + ", expiresIn=" + expiresIn + "]";
    }
}
