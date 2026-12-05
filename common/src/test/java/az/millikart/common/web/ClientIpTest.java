package az.millikart.common.web;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

// Поддельный заголовок не должен менять адрес клиента: иначе лимит попыток легко обойти.
class ClientIpTest {

    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "::1");

    // X-Real-IP пишет сам nginx, он важнее остальных.
    @Test
    @DisplayName("1. trusted peer, X-Real-IP present → X-Real-IP")
    void trustedPeer_xRealIpWins() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Real-IP", "203.0.113.7");
        request.addHeader("X-Forwarded-For", "9.9.9.9, 203.0.113.7");

        assertEquals("203.0.113.7", ClientIp.resolve(request, LOOPBACK));
    }

    // Берём последний адрес из X-Forwarded-For: первый мог подделать клиент.
    @Test
    @DisplayName("2. trusted peer, no X-Real-IP → the LAST element of X-Forwarded-For")
    void trustedPeer_forwardedForTakesTheLastElement() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Forwarded-For", "9.9.9.9, 203.0.113.7");

        assertEquals("203.0.113.7", ClientIp.resolve(request, LOOPBACK));
    }

    @Test
    @DisplayName("2b. a single-element X-Forwarded-For is that element")
    void trustedPeer_forwardedForWithOneElement() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Forwarded-For", " 203.0.113.7 ");

        assertEquals("203.0.113.7", ClientIp.resolve(request, LOOPBACK));
    }

    // Запрос пришёл не через наш прокси: заголовкам не верим.
    @Test
    @DisplayName("3. untrusted peer with forged headers → the peer address")
    void untrustedPeer_headersIgnored() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.50");
        request.addHeader("X-Real-IP", "9.9.9.9");
        request.addHeader("X-Forwarded-For", "9.9.9.9, 8.8.8.8");

        assertEquals("203.0.113.50", ClientIp.resolve(request, LOOPBACK));
    }

    @Test
    @DisplayName("4. no headers at all → the peer address")
    void noHeaders_peerAddress() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");

        assertEquals("127.0.0.1", ClientIp.resolve(request, LOOPBACK));
    }

    // В заголовке не адрес — берём адрес соединения.
    @Test
    @DisplayName("5. implausible X-Real-IP (empty, blanks, 500 chars, not an address) → the peer address")
    void implausibleHeader_peerAddress() {
        assertEquals("127.0.0.1", resolveWithRealIp(""));
        assertEquals("127.0.0.1", resolveWithRealIp("   "));
        assertEquals("127.0.0.1", resolveWithRealIp("1".repeat(500)));
        assertEquals("127.0.0.1", resolveWithRealIp("not-an-address"));
        assertEquals("127.0.0.1", resolveWithRealIp("1.2.3.4.5"));
        assertEquals("127.0.0.1", resolveWithRealIp("203.0.113.7 evil"));
        // Имя хоста — не адрес, и искать его в DNS нельзя.
        assertEquals("127.0.0.1", resolveWithRealIp("localhost"));
    }

    // Мусор в X-Real-IP не мешает прочитать X-Forwarded-For.
    @Test
    @DisplayName("5b. implausible X-Real-IP but a usable X-Forwarded-For → the last forwarded element")
    void implausibleRealIp_fallsThroughToForwardedFor() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Real-IP", "   ");
        request.addHeader("X-Forwarded-For", "9.9.9.9, 203.0.113.7");

        assertEquals("203.0.113.7", ClientIp.resolve(request, LOOPBACK));
    }

    // ::1 и 0:0:0:0:0:0:0:1 — один адрес, иначе прокси по IPv6 перестанет быть доверенным.
    @Test
    @DisplayName("6. ::1 in the trusted list works like 127.0.0.1, in either spelling")
    void ipv6Loopback_isTrustedTheSameWay() {
        MockHttpServletRequest shortForm = new MockHttpServletRequest();
        shortForm.setRemoteAddr("::1");
        shortForm.addHeader("X-Real-IP", "203.0.113.7");
        assertEquals("203.0.113.7", ClientIp.resolve(shortForm, LOOPBACK));

        MockHttpServletRequest longForm = new MockHttpServletRequest();
        longForm.setRemoteAddr("0:0:0:0:0:0:0:1");
        longForm.addHeader("X-Real-IP", "203.0.113.7");
        assertEquals("203.0.113.7", ClientIp.resolve(longForm, LOOPBACK));
    }

    // Без прокси перед сервисом не верим никаким заголовкам.
    @Test
    @DisplayName("7. empty trusted list → headers are never believed")
    void emptyTrustedList_headersNeverBelieved() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Real-IP", "9.9.9.9");
        request.addHeader("X-Forwarded-For", "9.9.9.9, 8.8.8.8");

        assertEquals("127.0.0.1", ClientIp.resolve(request, Set.of()));
        assertEquals("127.0.0.1", ClientIp.resolve(request, null));
    }

    private static String resolveWithRealIp(String headerValue) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Real-IP", headerValue);
        return ClientIp.resolve(request, LOOPBACK);
    }
}
