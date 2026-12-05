package az.millikart.common.web;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Set;

// Адрес клиента брать только здесь: X-Forwarded-For и X-Real-IP может подделать кто угодно. Без доверенных прокси
// заголовкам не верим.
public final class ClientIp {

    private static final String X_REAL_IP = "X-Real-IP";
    private static final String X_FORWARDED_FOR = "X-Forwarded-For";

    // Длина самого длинного IPv6: длинный заголовок не должен раздувать кэш лимита входа.
    private static final int MAX_TEXT_LENGTH = 45;

    private ClientIp() {
    }

    // Заголовкам верим только от своего прокси: сначала X-Real-IP, затем последний адрес X-Forwarded-For — остальные
    // прислал клиент.
    public static String resolve(HttpServletRequest request, Set<String> trustedProxies) {
        String peer = request.getRemoteAddr();
        if (!isTrusted(peer, trustedProxies)) {
            return peer;
        }

        String realIp = literal(request.getHeader(X_REAL_IP));
        if (realIp != null) {
            return realIp;
        }

        String forwardedFor = request.getHeader(X_FORWARDED_FOR);
        if (forwardedFor != null) {
            int lastSeparator = forwardedFor.lastIndexOf(',');
            String appendedByOurProxy = literal(
                    lastSeparator < 0 ? forwardedFor : forwardedFor.substring(lastSeparator + 1));
            if (appendedByOurProxy != null) {
                return appendedByOurProxy;
            }
        }

        return peer;
    }

    // Сравниваем адреса, а не текст: ::1 и 0:0:0:0:0:0:0:1 — один хост.
    private static boolean isTrusted(String peer, Set<String> trustedProxies) {
        if (trustedProxies == null || trustedProxies.isEmpty()) {
            return false;
        }
        String canonicalPeer = canonical(peer);
        if (canonicalPeer == null) {
            return false;
        }
        for (String trusted : trustedProxies) {
            if (canonicalPeer.equals(canonical(trusted))) {
                return true;
            }
        }
        return false;
    }

    private static String literal(String raw) {
        return parse(raw) == null ? null : raw.trim();
    }

    private static String canonical(String raw) {
        InetAddress address = parse(raw);
        return address == null ? null : address.getHostAddress();
    }

    private static InetAddress parse(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty() || value.length() > MAX_TEXT_LENGTH || !looksLikeLiteral(value)) {
            return null;
        }
        try {
            return InetAddress.getByName(value);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    // Пропускать только IP: иначе поддельный заголовок вызовет DNS-запрос на каждую попытку входа.
    private static boolean looksLikeLiteral(String value) {
        boolean ipv6 = value.indexOf(':') >= 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean allowed = (c >= '0' && c <= '9') || c == '.'
                    || (ipv6 && (c == ':' || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F')));
            if (!allowed) {
                return false;
            }
        }
        return true;
    }
}
