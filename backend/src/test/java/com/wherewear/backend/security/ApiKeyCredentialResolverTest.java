package com.wherewear.backend.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApiKeyCredentialResolverTest {

    private static final String KEY = "s3cret-key";
    private static final String OTHER_KEY = "other-key";

    private static String hashOf(String key) {
        return HexFormat.of().formatHex(ApiKeyCredentialResolver.sha256(key));
    }

    private final ApiKeyCredentialResolver resolver =
            new ApiKeyCredentialResolver(hashOf(KEY) + ":uid-1, " + hashOf(OTHER_KEY) + ":uid-2");

    @Test
    void resolvesUserFromBearerHeader() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + KEY);

        assertThat(resolver.resolveUserId(request)).contains("uid-1");
    }

    @Test
    void resolvesUserFromQueryParameter() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setParameter(ApiKeyCredentialResolver.QUERY_PARAM, OTHER_KEY);

        assertThat(resolver.resolveUserId(request)).contains("uid-2");
    }

    @Test
    void rejectsUnknownKey() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer wrong");

        assertThat(resolver.resolveUserId(request)).isEmpty();
    }

    @Test
    void rejectsRequestWithoutCredential() {
        assertThat(resolver.resolveUserId(new MockHttpServletRequest())).isEmpty();
    }

    @Test
    void rejectsEverythingWhenNoKeysConfigured() {
        ApiKeyCredentialResolver unconfigured = new ApiKeyCredentialResolver("");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + KEY);

        assertThat(unconfigured.resolveUserId(request)).isEmpty();
    }

    @Test
    void failsFastOnMalformedConfig() {
        assertThatThrownBy(() -> new ApiKeyCredentialResolver("not-a-hash:uid"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new ApiKeyCredentialResolver(hashOf(KEY)))
                .isInstanceOf(IllegalStateException.class);
    }
}
