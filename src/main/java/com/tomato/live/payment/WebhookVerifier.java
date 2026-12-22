package com.tomato.live.payment;

import com.tomato.live.common.ApiException;
import com.tomato.live.common.TomatoProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/** Checks "X-Signature: t=unix-seconds,v1=hex(HMAC-SHA256(secret, t + '.' + raw body))". */
@Component
public class WebhookVerifier {
    private final TomatoProperties props;

    public WebhookVerifier(TomatoProperties props) { this.props = props; }

    public void verify(byte[] rawBody, String header) {
        if (header == null || header.isBlank()) throw invalid("X-Signature header is missing");
        String timestamp = null;
        List<String> signatures = new ArrayList<>();
        for (String part : header.split(",")) {
            String[] pair = part.trim().split("=", 2);
            if (pair.length != 2) throw invalid("X-Signature header is malformed");
            if (pair[0].equals("t")) timestamp = pair[1];
            if (pair[0].equals("v1")) signatures.add(pair[1]);
        }
        if (timestamp == null || !timestamp.matches("\\d{1,12}") || signatures.isEmpty()) throw invalid("X-Signature header is malformed");

        byte[] expected = hmac(timestamp, rawBody);
        boolean genuine = false;
        for (String signature : signatures) genuine |= MessageDigest.isEqual(expected, unhex(signature));
        if (!genuine) throw invalid("Signature does not match");

        // Checked after the signature: only then is the timestamp itself trustworthy.
        long age = Math.abs(Instant.now().getEpochSecond() - Long.parseLong(timestamp));
        if (age > props.webhookTolerance().toSeconds()) {
            throw ApiException.unauthorized("STALE_SIGNATURE", "Signature timestamp is outside the allowed window");
        }
    }

    public String sign(byte[] rawBody) {
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(hmac(timestamp, rawBody));
    }

    private byte[] hmac(String timestamp, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(props.webhookSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(rawBody);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] unhex(String value) {
        try {
            return HexFormat.of().parseHex(value);
        } catch (IllegalArgumentException e) {
            return new byte[0];
        }
    }

    private static ApiException invalid(String message) { return ApiException.unauthorized("INVALID_SIGNATURE", message); }
}
