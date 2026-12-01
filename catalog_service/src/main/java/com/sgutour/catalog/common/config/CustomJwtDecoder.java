package com.sgutour.catalog.common.config;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

@Component
public class CustomJwtDecoder implements JwtDecoder {
    private final NimbusJwtDecoder delegate;
    private final TokenRevocationChecker revocation;

    @Autowired
    public CustomJwtDecoder(@Value("${jwt.signerKey}") String key, TokenRevocationChecker revocation) {
        this.delegate = NimbusJwtDecoder.withSecretKey(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"))
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        this.revocation = revocation;
    }

    public CustomJwtDecoder(String key) {
        this(key, null);
    }

    @Override
    public Jwt decode(String token) throws JwtException {
        Jwt jwt = delegate.decode(token);
        if ("refresh".equalsIgnoreCase(jwt.getClaimAsString("tokenType"))) {
            throw new BadJwtException("Refresh token cannot be used as an access token");
        }
        if (revocation != null) {
            revocation.verify(jwt);
        }
        return jwt;
    }
}
