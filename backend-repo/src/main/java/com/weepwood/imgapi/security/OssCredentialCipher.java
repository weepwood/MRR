package com.weepwood.imgapi.security;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/** Authenticated encryption for the dedicated write-only OSS credential store. */
public final class OssCredentialCipher {
    private static final byte VERSION = 1;
    private static final int NONCE_LENGTH = 12;
    private static final int MAX_VALUE_BYTES = 1024;
    private static final byte[] AAD = "MRR-OSS-CREDENTIAL-V1".getBytes(StandardCharsets.US_ASCII);
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public OssCredentialCipher(byte[] key) {
        if (key == null || key.length != 32) throw new IllegalArgumentException("OSS 凭据主密钥无效");
        this.key = new SecretKeySpec(key.clone(), "AES");
    }

    public String encrypt(String id, String secret) {
        return encrypt(id, secret, null);
    }

    public String encrypt(String id, String secret, OssStorageTarget target) {
        byte[] idBytes = id.getBytes(StandardCharsets.UTF_8);
        byte[] secretBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (idBytes.length == 0 || secretBytes.length == 0 || idBytes.length > MAX_VALUE_BYTES || secretBytes.length > MAX_VALUE_BYTES)
            throw new IllegalArgumentException("OSS 凭据格式无效");
        byte[] targetBytes = target == null ? new byte[0] : (target.endpoint() + "\n" + target.bucket() + "\n" + target.region() + (target.pathStyleAccess()==null ? "" : "\n"+target.pathStyleAccess())).getBytes(StandardCharsets.UTF_8);
        byte version = target == null ? VERSION : target.pathStyleAccess()==null ? (byte)2 : (byte)3;
        byte[] plain = ByteBuffer.allocate(8 + idBytes.length + secretBytes.length + targetBytes.length)
                .putInt(idBytes.length).put(idBytes).putInt(secretBytes.length).put(secretBytes).put(targetBytes).array();
        byte[] nonce = new byte[NONCE_LENGTH];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(AAD);
            if (version != VERSION) cipher.updateAAD(new byte[]{version});
            byte[] encrypted = cipher.doFinal(plain);
            return Base64.getEncoder().encodeToString(ByteBuffer.allocate(1 + NONCE_LENGTH + encrypted.length)
                    .put(version).put(nonce).put(encrypted).array());
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("OSS 凭据加密失败");
        } finally {
            java.util.Arrays.fill(plain, (byte) 0);
            java.util.Arrays.fill(idBytes, (byte) 0);
            java.util.Arrays.fill(secretBytes, (byte) 0);
        }
    }

    public Credentials decrypt(String value) {
        byte[] plain = null;
        try {
            byte[] frame = Base64.getDecoder().decode(value);
            if (frame.length < 1 + NONCE_LENGTH + 16 + 8 || (frame[0] != VERSION && frame[0] != 2 && frame[0] != 3)) throw new IllegalArgumentException();
            byte[] nonce = java.util.Arrays.copyOfRange(frame, 1, 1 + NONCE_LENGTH);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(AAD);
            if (frame[0] != VERSION) cipher.updateAAD(new byte[]{frame[0]});
            plain = cipher.doFinal(frame, 1 + NONCE_LENGTH, frame.length - 1 - NONCE_LENGTH);
            ByteBuffer buffer = ByteBuffer.wrap(plain);
            int idLength = buffer.getInt();
            if (idLength <= 0 || idLength > MAX_VALUE_BYTES || idLength > buffer.remaining() - 4) throw new IllegalArgumentException();
            byte[] id = new byte[idLength];
            buffer.get(id);
            int secretLength = buffer.getInt();
            if (secretLength <= 0 || secretLength > MAX_VALUE_BYTES || secretLength > buffer.remaining() || (frame[0] == VERSION && secretLength != buffer.remaining())) throw new IllegalArgumentException();
            byte[] secret = new byte[secretLength];
            buffer.get(secret);
            try {
                OssStorageTarget target = null;
                if (frame[0] != VERSION) {
                    byte[] rest = new byte[buffer.remaining()];
                    buffer.get(rest);
                    String[] fields = new String(rest, StandardCharsets.UTF_8).split("\n", -1);
                    if (frame[0]==2 && fields.length==3) target=OssStorageTarget.parse(fields[0],fields[1],fields[2]);
                    else if(frame[0]==3&&fields.length==4&&("true".equals(fields[3])||"false".equals(fields[3])))
                        target=OssStorageTarget.parse(fields[0],fields[1],fields[2],Boolean.valueOf(fields[3]));
                    else throw new IllegalArgumentException();
                }
                return new Credentials(new String(id, StandardCharsets.UTF_8), new String(secret, StandardCharsets.UTF_8), target);
            }
            finally { java.util.Arrays.fill(id, (byte) 0); java.util.Arrays.fill(secret, (byte) 0); }
        } catch (GeneralSecurityException | IllegalArgumentException | java.nio.BufferUnderflowException exception) {
            throw new IllegalStateException("OSS 凭据无法解密，请检查主密钥和备份");
        } finally {
            if (plain != null) java.util.Arrays.fill(plain, (byte) 0);
        }
    }

    public record Credentials(String id, String secret, OssStorageTarget target) {
        public Credentials(String id, String secret) { this(id, secret, null); }
        @Override public String toString() { return "Credentials[REDACTED]"; }
    }
}
