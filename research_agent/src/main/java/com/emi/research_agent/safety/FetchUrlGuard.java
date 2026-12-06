package com.emi.research_agent.safety;

import org.springframework.stereotype.Component;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;

@Component
public class FetchUrlGuard {
    public void validate(URI uri) {
        if (uri == null || uri.getScheme() == null
                || !(uri.getScheme().equalsIgnoreCase("http") || uri.getScheme().equalsIgnoreCase("https"))
                || uri.getHost() == null || uri.getUserInfo() != null) {
            throw new UnsafeUrlException("Only absolute HTTP(S) URLs without credentials are allowed");
        }

        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.equals("localhost") || host.endsWith(".localhost")
                || host.endsWith(".local") || host.endsWith(".internal")
                || host.equals("metadata") || host.equals("metadata.google.internal")) {
            throw new UnsafeUrlException("Local and metadata hosts are not allowed");
        }

        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) {
                throw new UnsafeUrlException("URL host did not resolve");
            }
            for (InetAddress address : addresses) {
                if (isNonPublicAddress(address)) {
                    throw new UnsafeUrlException("URL resolves to a non-public network address");
                }
            }
        } catch (UnknownHostException exception) {
            throw new UnsafeUrlException("URL host could not be resolved", exception);
        }
    }

    private boolean isNonPublicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }

        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address) {
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            int third = bytes[2] & 0xff;
            return first == 0 || first == 10 || first == 127
                    || first == 100 && second >= 64 && second <= 127
                    || first == 169 && second == 254
                    || first == 172 && second >= 16 && second <= 31
                    || first == 192 && second == 168
                    || first == 192 && second == 0 && third == 0
                    || first == 192 && second == 0 && third == 2
                    || first == 192 && second == 88 && third == 99
                    || first == 198 && (second == 18 || second == 19)
                    || first == 198 && second == 51 && third == 100
                    || first == 203 && second == 0 && third == 113
                    || first >= 224;
        }

        int first = bytes[0] & 0xff;
        int second = bytes[1] & 0xff;
        return (first & 0xe0) != 0x20
                || (first & 0xfe) == 0xfc
                || first == 0x20 && second == 0x01 && (bytes[2] & 0xff) == 0x0d;
    }

    public static class UnsafeUrlException extends RuntimeException {
        public UnsafeUrlException(String message) {
            super(message);
        }

        public UnsafeUrlException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
