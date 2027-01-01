package com.weepwood.imgapi.entity;

import lombok.Data;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

@Data
public class AuthRole {
    private String code;
    private String name;
    private String description;
    private String permissions;
    private Integer sortOrder;

    /** State precondition for an edit; not a credential or an authorization check. */
    public String getEditVersion() {
        String state = field(code) + field(name) + field(description) + field(permissions)
                + field(sortOrder == null ? null : sortOrder.toString());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(state.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static String field(String value) {
        return value == null ? "-1:" : value.length() + ":" + value;
    }

}
