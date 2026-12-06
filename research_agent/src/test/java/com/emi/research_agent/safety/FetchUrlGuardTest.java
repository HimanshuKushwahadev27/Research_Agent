package com.emi.research_agent.safety;

import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FetchUrlGuardTest {
    private final FetchUrlGuard guard = new FetchUrlGuard();

    @Test
    void rejectsLocalPrivateLinkLocalAndNonHttpUrls() {
        assertThatThrownBy(() -> guard.validate(URI.create("http://127.0.0.1/")))
                .isInstanceOf(FetchUrlGuard.UnsafeUrlException.class);
        assertThatThrownBy(() -> guard.validate(URI.create("http://169.254.169.254/latest/meta-data/")))
                .isInstanceOf(FetchUrlGuard.UnsafeUrlException.class);
        assertThatThrownBy(() -> guard.validate(URI.create("http://localhost/")))
                .isInstanceOf(FetchUrlGuard.UnsafeUrlException.class);
        assertThatThrownBy(() -> guard.validate(URI.create("file:///etc/passwd")))
                .isInstanceOf(FetchUrlGuard.UnsafeUrlException.class);
    }

    @Test
    void acceptsPublicIpLiteralOverHttp() {
        assertThatCode(() -> guard.validate(URI.create("https://8.8.8.8/")))
                .doesNotThrowAnyException();
    }
}
