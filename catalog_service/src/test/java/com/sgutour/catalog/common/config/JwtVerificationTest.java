package com.sgutour.catalog.common.config;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtException;

import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

class JwtVerificationTest {
    private static final String KEY = "k".repeat(64);

    private String token(String key, long expiry, String tokenType) throws Exception {
        var builder = new JWTClaimsSet.Builder()
                .subject("2")
                .issueTime(new Date(System.currentTimeMillis() - 120000))
                .expirationTime(new Date(expiry))
                .claim("scope", "SGU_SUPER_ADMIN");
        if (tokenType != null) {
            builder.claim("tokenType", tokenType);
        }
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), builder.build());
        jwt.sign(new MACSigner(key));
        return jwt.serialize();
    }

    @Test
    void rejectsForgedAdminToken() throws Exception {
        String forged = token("x".repeat(64), System.currentTimeMillis() + 60000, null);
        assertThrows(JwtException.class, () -> new CustomJwtDecoder(KEY).decode(forged));
    }

    @Test
    void rejectsExpiredAndMalformedTokens() throws Exception {
        String expired = token(KEY, System.currentTimeMillis() - 120000, null);
        var decoder = new CustomJwtDecoder(KEY);
        assertThrows(JwtException.class, () -> decoder.decode(expired));
        assertThrows(JwtException.class, () -> decoder.decode("invalid"));
    }

    @Test
    void rejectsRefreshTokenAndRevokedToken() throws Exception {
        String refresh = token(KEY, System.currentTimeMillis() + 60000, "refresh");
        var decoder = new CustomJwtDecoder(KEY);
        assertThrows(BadJwtException.class, () -> decoder.decode(refresh));

        TokenRevocationChecker checker = mock(TokenRevocationChecker.class);
        doThrow(new BadJwtException("revoked")).when(checker).verify(any());
        var checkedDecoder = new CustomJwtDecoder(KEY, checker);
        String valid = token(KEY, System.currentTimeMillis() + 60000, null);
        assertThrows(BadJwtException.class, () -> checkedDecoder.decode(valid));
    }

    @Test
    void acceptsValidSignedToken() throws Exception {
        TokenRevocationChecker checker = mock(TokenRevocationChecker.class);
        doNothing().when(checker).verify(any());
        assertEquals("2", new CustomJwtDecoder(KEY, checker)
                .decode(token(KEY, System.currentTimeMillis() + 60000, null))
                .getSubject());
    }
}
