package com.example.util;

import java.nio.charset.StandardCharsets;

/** Relies on Tomcat's internal copy of Commons Codec, which Tomcat 11 removed. */
public final class LegacyCodec {

    private LegacyCodec() {
    }

    public static String encode(String s) {
        return org.apache.tomcat.util.codec.binary.Base64.encodeBase64String(s.getBytes(StandardCharsets.UTF_8));
    }
}
