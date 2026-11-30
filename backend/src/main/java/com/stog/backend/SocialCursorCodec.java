package com.stog.backend;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

import org.springframework.stereotype.Component;

/**
 * Opaque keyset cursors for social lists, sealed like {@link TripCursorCodec} (AES-GCM, process key) and bound to the viewer,
 * the list and its scope (author or post). The position is the last row's (sort time, id). Cursors expire after 24 hours
 * and on server restart; clients reload from the first page on INVALID_CURSOR.
 */
@Component
final class SocialCursorCodec {
    enum Endpoint { FEED, USER_POSTS, LIKED_POSTS, COMMENTS, NOTIFICATIONS, PRIVATE_POSTS }

    static final UUID NO_SCOPE = new UUID(0, 0);
    private static final byte VERSION = 1;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final Duration LIFETIME = Duration.ofHours(24);
    private static final byte[] AAD = "STOG_SOCIAL_CURSOR_V1".getBytes(StandardCharsets.US_ASCII);

    private final SecretKey key;
    private final SecureRandom random;
    private final Clock clock;

    record Position(Instant at, UUID id) {}

    SocialCursorCodec() { this(newKey(), new SecureRandom(), Clock.systemUTC()); }

    SocialCursorCodec(SecretKey key, SecureRandom random, Clock clock) { this.key = key; this.random = random; this.clock = clock; }

    String encode(UUID viewer, Endpoint endpoint, UUID scope, Position position) {
        try {
            ByteArrayOutputStream payload = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(payload)) {
                out.writeByte(VERSION);
                out.writeLong(clock.instant().toEpochMilli());
                writeUuid(out, viewer);
                out.writeByte(endpoint.ordinal());
                writeUuid(out, scope);
                out.writeLong(position.at().getEpochSecond());
                out.writeInt(position.at().getNano());
                writeUuid(out, position.id());
            }
            byte[] nonce = new byte[NONCE_BYTES];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(AAD);
            byte[] sealed = cipher.doFinal(payload.toByteArray());
            byte[] token = Arrays.copyOf(nonce, nonce.length + sealed.length);
            System.arraycopy(sealed, 0, token, nonce.length, sealed.length);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(token);
        } catch (Exception exception) {
            throw new IllegalStateException("Cursor encryption failed", exception);
        }
    }

    Position decode(String token, UUID viewer, Endpoint endpoint, UUID scope) {
        if (token == null || token.isEmpty() || token.length() > 256 || !token.matches("[A-Za-z0-9_-]+")) throw invalid();
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(token);
            if (bytes.length <= NONCE_BYTES + 16) throw invalid();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, Arrays.copyOfRange(bytes, 0, NONCE_BYTES)));
            cipher.updateAAD(AAD);
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(cipher.doFinal(Arrays.copyOfRange(bytes, NONCE_BYTES, bytes.length))))) {
                if (in.readUnsignedByte() != VERSION) throw invalid();
                Instant issued = Instant.ofEpochMilli(in.readLong());
                Instant now = clock.instant();
                if (now.isBefore(issued) || !now.isBefore(issued.plus(LIFETIME))) throw invalid();
                if (!readUuid(in).equals(viewer) || in.readUnsignedByte() != endpoint.ordinal() || !readUuid(in).equals(scope)) throw invalid();
                Instant at = Instant.ofEpochSecond(in.readLong(), in.readInt());
                UUID id = readUuid(in);
                try { in.readByte(); throw invalid(); } catch (EOFException expected) { return new Position(at, id); }
            }
        } catch (SocialException exception) {
            throw exception;
        } catch (Exception exception) {
            throw invalid();
        }
    }

    private static void writeUuid(DataOutputStream out, UUID value) throws Exception {
        out.writeLong(value.getMostSignificantBits());
        out.writeLong(value.getLeastSignificantBits());
    }

    private static UUID readUuid(DataInputStream in) throws Exception { return new UUID(in.readLong(), in.readLong()); }

    private static SecretKey newKey() {
        try {
            KeyGenerator generator = KeyGenerator.getInstance("AES");
            generator.init(256, new SecureRandom());
            return generator.generateKey();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("AES-256 is unavailable", exception);
        }
    }

    private static SocialException invalid() { return new SocialException(400, "INVALID_CURSOR", "The cursor is invalid"); }
}
