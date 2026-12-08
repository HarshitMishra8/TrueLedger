package com.trueledger.idempotency;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Fingerprint of a request, used to detect "same Idempotency-Key, different request"
 * (422 IDEMPOTENCY_KEY_REUSED).
 *
 * <p>Hashes the PARSED fields, not the raw JSON bytes, so whitespace and key order in the
 * client's JSON do not matter. Canonical form, fed into SHA-256:
 * <pre>
 *   endpoint, then each field sorted by name:  name, value
 *   every string encoded as  S&lt;byteLength&gt;:&lt;utf-8 bytes&gt;   and null as  N
 * </pre>
 * Length prefixes make the encoding unambiguous: no two different field maps can produce the
 * same byte sequence (e.g. {@code a="x|b"} vs {@code a="x", b=""}), and null differs from "null".
 *
 * <p>Values are compared exactly as sent: {@code "500"} and {@code "500.00"} are different
 * requests. Stripe behaves the same way; a client retry sends identical parameters.
 */
public final class RequestHasher {

    private RequestHasher() {
    }

    /**
     * @param endpoint e.g. {@code "POST /api/v1/deposits"}; part of the hash, so one key
     *                 cannot be reused across endpoints
     * @param fields   the request's fields by name; values may be null
     * @return 64 lowercase hex characters (matches ck_idempotency_request_hash_hex)
     */
    public static String hash(String endpoint, Map<String, String> fields) {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(fields, "fields");
        MessageDigest sha256 = newSha256();
        update(sha256, endpoint);
        for (Map.Entry<String, String> field : new TreeMap<>(fields).entrySet()) { // sorted by name
            update(sha256, field.getKey());
            update(sha256, field.getValue());
        }
        return HexFormat.of().formatHex(sha256.digest());
    }

    private static void update(MessageDigest digest, String value) {
        if (value == null) {
            digest.update((byte) 'N');
            return;
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(("S" + bytes.length + ":").getBytes(StandardCharsets.US_ASCII));
        digest.update(bytes);
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256"); // a new instance per call: not thread-safe
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java platform", e);
        }
    }
}
