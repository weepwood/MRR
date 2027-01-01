package com.weepwood.imgapi.security;

import org.apache.commons.codec.digest.DigestUtils;

import java.util.Set;

/** Fingerprints of the already-published bcrypt strings, never usable as credentials. */
public final class PublishedSeedCredentials {
    public static final String DISABLED_MARKER = "!mrr-disabled-published-seed-v1!";
    private static final Set<String> FINGERPRINTS = Set.of(
            "bcab21e38755de1bfa5426872b78b35a94c2353f64f9567055787b6bafafd672",
            "d0d597cac16eccf219c4dc389494a736dd4c92ca5376a1cfb36a7867be6557e2",
            "41b87a6ca79514da76a9f1e40f0a07b16b83079eb3ab5cc3ac1d8bb58e550211",
            "6bdbcfbd8a60d6aa7a652113e8183119bafefd0058900d59226b1ceee840764c"
    );

    private PublishedSeedCredentials() {}

    public static boolean isPublishedSeed(String encodedPassword) {
        return encodedPassword != null && FINGERPRINTS.contains(DigestUtils.sha256Hex(encodedPassword));
    }
}
