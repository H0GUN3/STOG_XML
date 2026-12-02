package com.stog.backend;

/** {@code nickname} and {@code realName} are the provider's profile names when the user shared them, otherwise null. */
record ProviderIdentity(String subject, long credentialExpiresIn, String nickname, String realName) {}
