package com.ambutrack.api.infra.intake;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class TrackingTokenService {
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final int TOKEN_BYTES = 32;

    private final byte[] secret;

    public TrackingTokenService(
            @Value("${ambutrack.security.tracking-token-secret}") String secret) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        if (this.secret.length < TOKEN_BYTES) {
            throw new IllegalArgumentException(
                    "AMBUTRACK_TRACKING_TOKEN_SECRET must be at least 32 bytes");
        }
    }

    public byte[] createToken(UUID tripId) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret, HMAC_ALGORITHM));
            return mac.doFinal(ByteBuffer.allocate(Long.BYTES * 2)
                    .putLong(tripId.getMostSignificantBits())
                    .putLong(tripId.getLeastSignificantBits())
                    .array());
        } catch (java.security.GeneralSecurityException exception) {
            throw new IllegalStateException("Unable to create tracking token", exception);
        }
    }

    public byte[] hash(byte[] token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public String encode(byte[] token) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(token);
    }

    public boolean matches(String presentedToken, byte[] storedHash) {
        byte[] candidateHash = new byte[32];
        if (presentedToken != null) {
            try {
                byte[] candidate = Base64.getUrlDecoder().decode(presentedToken);
                if (candidate.length == TOKEN_BYTES) {
                    candidateHash = hash(candidate);
                }
            } catch (IllegalArgumentException ignored) {
                candidateHash = new byte[32];
            }
        }
        return MessageDigest.isEqual(candidateHash, storedHash);
    }
}
