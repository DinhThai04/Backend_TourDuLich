package com.sgutour.catalog.file.service;

import com.sgutour.catalog.file.config.AvatarWritePermissionClient;
import org.springframework.stereotype.Component;

/** Delegates avatar write permission to Auth, which owns account/role data. */
@Component
public class AvatarWritePolicy {
    private final AvatarWritePermissionClient client;

    public AvatarWritePolicy(AvatarWritePermissionClient client) {
        this.client = client;
    }

    public void requireWritable(String ownerId, boolean lockTarget) {
        client.requireWritable(ownerId, lockTarget);
    }
}
