package com.wellnessapp.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

@Service
public class AccountEmailOutbox {
    private final JdbcTemplate database;
    private final TransactionTemplate transaction;
    private final PasswordResetMailService mail;
    private final SecretKeySpec codeKey;

    public AccountEmailOutbox(JdbcTemplate database, PlatformTransactionManager transactions,
                              PasswordResetMailService mail, @Value("${app.jwt.secret}") String secret) {
        this.database = database;
        this.transaction = new TransactionTemplate(transactions);
        this.mail = mail;
        this.codeKey = new SecretKeySpec(sign(new SecretKeySpec(io.jsonwebtoken.io.Decoders.BASE64.decode(secret), "HmacSHA256"),
                "mr-care/account-email/key/v1"), "HmacSHA256");
    }

    // The random job ID and server secret allow retrying the same code without storing it.
    String codeFor(UUID jobId) {
        byte[] digest = sign(codeKey, jobId.toString());
        long value = java.nio.ByteBuffer.wrap(digest).getLong();
        return String.format(Locale.ROOT, "%06d", Long.remainderUnsigned(value, 1_000_000));
    }

    private static byte[] sign(SecretKeySpec key, String message) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
        } catch (java.security.GeneralSecurityException error) {
            throw new IllegalStateException("Could not prepare account email", error);
        }
    }

    void enqueue(UUID id, Long verificationOtp, Long resetOtp) {
        database.update("""
                insert into account_email_outbox(id, verification_otp_id, reset_otp_id, next_attempt_at)
                values (?, ?, ?, ?)
                """, id, verificationOtp, resetOtp, stamp(Instant.now()));
    }

    public boolean deliver(UUID requestedId) {
        var job = transaction.execute(status -> claim(requestedId));
        if (job == null) return false;
        Instant now = Instant.now();
        boolean retry = false;
        if (job.attempts() <= 5 && job.email() != null && job.expiresAt().isAfter(now)) {
            long minutes = Math.max(1, (Duration.between(now, job.expiresAt()).toSeconds() + 59) / 60);
            try {
                String code = codeFor(job.id());
                if (job.verification()) mail.sendVerificationOtp(job.email(), job.name(), code, minutes);
                else mail.sendOtp(job.email(), job.name(), code, minutes);
            } catch (RuntimeException error) {
                retry = job.attempts() < 5;
            }
        }
        boolean retryLater = retry;
        transaction.executeWithoutResult(status -> {
            Instant next = Instant.now().plusSeconds(15L << Math.min(job.attempts() - 1, 4));
            if (retryLater && next.isBefore(job.expiresAt())) {
                database.update("""
                        update account_email_outbox set claim_token = null, lease_until = null, next_attempt_at = ?
                        where id = ? and claim_token = ?
                        """, stamp(next), job.id(), job.token());
            } else {
                database.update("delete from account_email_outbox where id = ? and claim_token = ?", job.id(), job.token());
            }
        });
        return true;
    }

    private Job claim(UUID requestedId) {
        var now = Instant.now();
        var ids = database.query("""
                select id from account_email_outbox
                where next_attempt_at <= ? and (lease_until is null or lease_until <= ?)
                """ + (requestedId == null ? "" : " and id = ? ") + """
                 order by next_attempt_at, id limit 1 for update skip locked
                """, (row, index) -> row.getObject("id", UUID.class),
                requestedId == null ? new Object[]{stamp(now), stamp(now)}
                        : new Object[]{stamp(now), stamp(now), requestedId});
        if (ids.isEmpty()) return null;

        UUID id = ids.getFirst(), token = UUID.randomUUID();
        var job = database.queryForObject("""
                select e.attempts, e.verification_otp_id, u.email, u.full_name,
                       coalesce(v.expires_at, r.expires_at) as expires_at
                from account_email_outbox e
                left join email_verification_otps v on v.id = e.verification_otp_id and v.consumed_at is null
                left join password_reset_otps r on r.id = e.reset_otp_id and r.consumed_at is null
                left join users u on u.id = coalesce(v.user_id, r.user_id)
                    and (v.id is null or (u.status = 'PENDING' and u.email_verified_at is null))
                where e.id = ?
                """, (row, index) -> {
                    var expires = row.getObject("expires_at", OffsetDateTime.class);
                    return new Job(id, token, row.getObject("verification_otp_id") != null, row.getString("email"),
                            row.getString("full_name"), expires == null ? now : expires.toInstant(), row.getInt("attempts") + 1);
                }, id);
        database.update("update account_email_outbox set claim_token = ?, lease_until = ?, attempts = ? where id = ?",
                token, stamp(now.plusSeconds(120)), job.attempts(), id);
        return job;
    }

    private static OffsetDateTime stamp(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MILLIS).atOffset(ZoneOffset.UTC);
    }

    private record Job(UUID id, UUID token, boolean verification, String email, String name, Instant expiresAt, int attempts) {}
}
