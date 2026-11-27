package com.sgutour.catalog.common.config;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

@Component
public class TokenRevocationChecker {
    private final CatalogAuthSessionClient authSessionClient;

    public TokenRevocationChecker(CatalogAuthSessionClient authSessionClient) {
        this.authSessionClient = authSessionClient;
    }

    public void verify(Jwt jwt) {
        authSessionClient.requireActiveSession(jwt);
    }
}
