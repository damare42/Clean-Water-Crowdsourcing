package server.web;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ClientAddressResolverTest {

    private static MockHttpServletRequest request(String remote, String... forwardedFor) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remote);
        for (String header : forwardedFor) {
            request.addHeader("X-Forwarded-For", header);
        }
        return request;
    }

    @Test
    void withoutTrustedProxiesTheConnectionAddressIsUsedAndForwardedForIgnored() {
        ClientAddressResolver resolver = new ClientAddressResolver(List.of());
        assertEquals("203.0.113.9", resolver.resolve(request("203.0.113.9", "198.51.100.1")));
    }

    @Test
    void behindATrustedProxyTheRightmostUntrustedHopIsTheClient() {
        ClientAddressResolver resolver = new ClientAddressResolver(List.of("10.0.0.0/8", "127.0.0.1"));
        // "6.6.6.6" was sent by the client itself; 198.51.100.7 was added by our proxy.
        assertEquals("198.51.100.7", resolver.resolve(request("10.1.2.3", "6.6.6.6, 198.51.100.7")));
        assertEquals("198.51.100.7", resolver.resolve(request("127.0.0.1", "6.6.6.6", "198.51.100.7, 10.9.9.9")));
        assertEquals("10.1.2.3", resolver.resolve(request("10.1.2.3")), "no header: the proxy itself");
        assertEquals("10.1.2.3", resolver.resolve(request("10.1.2.3", "evil.example.org")), "names are not addresses");
        assertEquals("2001:db8:0:0:0:0:0:1", resolver.resolve(request("10.1.2.3", "[2001:db8::1]")));
    }

    @Test
    void onlyIpLiteralsAreAccepted() {
        assertEquals("192.0.2.1", ClientAddressResolver.normalize(" 192.0.2.1 "));
        assertEquals("0:0:0:0:0:0:0:1", ClientAddressResolver.normalize("::1"));
        assertNull(ClientAddressResolver.normalize("localhost"));
        assertNull(ClientAddressResolver.normalize("deadbeef"));
        assertNull(ClientAddressResolver.normalize("256.1.1.1"));
        assertNull(ClientAddressResolver.normalize("fe80::1%eth0"));
        assertNull(ClientAddressResolver.normalize(null));
        // Would be looked up as host names by InetAddress: refused before that.
        assertNull(ClientAddressResolver.normalize(".:1"));
        assertNull(ClientAddressResolver.normalize("..::"));
        assertNull(ClientAddressResolver.normalize("1:zz"));
        assertNull(ClientAddressResolver.normalize("12345::"));
        assertThrows(IllegalArgumentException.class, () -> new ClientAddressResolver(List.of("proxy.local")));
    }
}
