package io.github.hackermanme.flashapi.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import io.github.hackermanme.flashapi.json.Json;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

/** What waits for a person: nothing is stored, the pending action is a signed text that expires. */
final class McpApprovals {

    private static final int MAX_TOKEN = 6000; // it travels in an address
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

    /** @param state fingerprint of the record as the person sees it */
    record Pending(String tool, Map<String, Object> args, String user, String client, String state, long exp) {}

    private final byte[] secret;
    private final int ttlSeconds;

    McpApprovals(String secret, int ttlSeconds) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.ttlSeconds = ttlSeconds;
    }

    long expiry() {
        return Instant.now().getEpochSecond() + ttlSeconds;
    }

    String sign(Pending pending) {
        try {
            String payload = ENCODER.encodeToString(Json.MAPPER.writeValueAsBytes(pending));
            String token = payload + "." + seal(payload);
            if (token.length() > MAX_TOKEN) throw new FlashApiException(ErrorCode.BODY_TOO_LARGE);
            return token;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    Pending read(String token) {
        int dot = token == null ? -1 : token.indexOf('.');
        if (dot < 0 || !MessageDigest.isEqual(token.substring(dot + 1).getBytes(StandardCharsets.UTF_8),
                seal(token.substring(0, dot)).getBytes(StandardCharsets.UTF_8))) {
            throw new FlashApiException(ErrorCode.APPROVAL_INVALID);
        }
        try {
            Pending pending = Json.MAPPER.readValue(Base64.getUrlDecoder().decode(token.substring(0, dot)), Pending.class);
            if (pending.exp() < Instant.now().getEpochSecond()) throw new FlashApiException(ErrorCode.APPROVAL_INVALID);
            return pending;
        } catch (IOException e) {
            throw new FlashApiException(ErrorCode.APPROVAL_INVALID);
        }
    }

    private String seal(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return ENCODER.encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
