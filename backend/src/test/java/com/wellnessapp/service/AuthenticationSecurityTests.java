package com.wellnessapp.service;

import com.wellnessapp.dto.auth.ForgotPasswordRequest;
import com.wellnessapp.dto.auth.RegisterRequest;
import com.wellnessapp.dto.auth.ResetPasswordRequest;
import com.wellnessapp.entity.PasswordResetOtp;
import com.wellnessapp.entity.User;
import com.wellnessapp.exception.BadRequestException;
import com.wellnessapp.repository.PasswordResetOtpRepository;
import com.wellnessapp.repository.UserProfileRepository;
import com.wellnessapp.repository.UserRepository;
import com.wellnessapp.security.JwtTokenProvider;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AuthenticationSecurityTests {
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    @Test
    void manualRegistrationStoresOnlyABcryptHash() {
        UserRepository users = mock(UserRepository.class);
        UserProfileRepository profiles = mock(UserProfileRepository.class);
        when(users.save(any())).thenAnswer(invocation -> {
            User saved = invocation.getArgument(0); saved.setId(42L); return saved;
        });
        AuthService service = new AuthService(users, encoder, mock(AuthenticationManager.class),
                mock(JwtTokenProvider.class), profiles,
                mock(MediaStorageService.class), mock(EmailVerificationService.class), new org.springframework.transaction.support.AbstractPlatformTransactionManager() {
                    protected Object doGetTransaction() { return new Object(); }
                    protected void doBegin(Object tx, org.springframework.transaction.TransactionDefinition definition) {}
                    protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status) {}
                    protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus status) {}
                });

        service.register(new RegisterRequest("Test Member", "member@example.com", "MemberPass123!",
                28, 170, 65.0, "Wellness", "Vegetarian"));

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(users).save(saved.capture());
        assertThat(saved.getValue().getPasswordHash()).isNotEqualTo("MemberPass123!").startsWith("$2");
        assertThat(encoder.matches("MemberPass123!", saved.getValue().getPasswordHash())).isTrue();
        verify(profiles).save(any());
    }

    @Test
    void otpIsHashedAndNeverStoredAsPlainText() {
        UserRepository users = mock(UserRepository.class);
        PasswordResetOtpRepository codes = mock(PasswordResetOtpRepository.class);
        PasswordResetMailService mail = mock(PasswordResetMailService.class);
        User user = user("old-password", 0L);
        when(users.findForUpdateByEmailIgnoreCase(user.getEmail())).thenReturn(Optional.of(user));
        when(codes.findFirstByUserIdAndConsumedAtIsNullOrderByCreatedAtDesc(user.getId())).thenReturn(Optional.empty());
        var outbox = mock(AccountEmailOutbox.class);
        when(outbox.codeFor(any())).thenReturn("123456");
        when(codes.save(any())).thenAnswer(call -> {
            PasswordResetOtp code = call.getArgument(0);
            code.setId(19L);
            return code;
        });
        PasswordResetService service = resetService(users, codes, mail, outbox);

        service.request(new ForgotPasswordRequest(user.getEmail()));

        ArgumentCaptor<PasswordResetOtp> saved = ArgumentCaptor.forClass(PasswordResetOtp.class);
        verify(codes).save(saved.capture());
        var job = ArgumentCaptor.forClass(java.util.UUID.class);
        verify(outbox).enqueue(job.capture(), isNull(), eq(19L));
        verify(outbox).deliver(job.getValue());
        assertThat(saved.getValue().getCodeHash()).isNotEqualTo("123456").startsWith("$2");
        assertThat(encoder.matches("123456", saved.getValue().getCodeHash())).isTrue();
    }

    @Test
    void successfulResetHashesPasswordConsumesOtpAndRevokesExistingJwtVersion() {
        UserRepository users = mock(UserRepository.class);
        PasswordResetOtpRepository codes = mock(PasswordResetOtpRepository.class);
        PasswordResetMailService mail = mock(PasswordResetMailService.class);
        User user = user("old-password", 3L);
        PasswordResetOtp code = PasswordResetOtp.builder().user(user).codeHash(encoder.encode("123456"))
                .attempts(0).expiresAt(Instant.now().plusSeconds(300)).build();
        when(users.findForUpdateByEmailIgnoreCase(user.getEmail())).thenReturn(Optional.of(user));
        when(codes.findFirstByUserIdAndConsumedAtIsNullOrderByCreatedAtDesc(user.getId())).thenReturn(Optional.of(code));

        resetService(users, codes, mail).reset(new ResetPasswordRequest(user.getEmail(), "123456", "NewPassword123!"));

        assertThat(encoder.matches("NewPassword123!", user.getPasswordHash())).isTrue();
        assertThat(user.getTokenVersion()).isEqualTo(4L);
        assertThat(code.getConsumedAt()).isNotNull();
    }

    @Test
    void invalidOtpConsumesItsLimitedAttempts() {
        UserRepository users = mock(UserRepository.class);
        PasswordResetOtpRepository codes = mock(PasswordResetOtpRepository.class);
        User user = user("old-password", 0L);
        PasswordResetOtp code = PasswordResetOtp.builder().user(user).codeHash(encoder.encode("123456"))
                .attempts(4).expiresAt(Instant.now().plusSeconds(300)).build();
        when(users.findForUpdateByEmailIgnoreCase(user.getEmail())).thenReturn(Optional.of(user));
        when(codes.findFirstByUserIdAndConsumedAtIsNullOrderByCreatedAtDesc(user.getId())).thenReturn(Optional.of(code));

        assertThatThrownBy(() -> resetService(users, codes, mock(PasswordResetMailService.class))
                .reset(new ResetPasswordRequest(user.getEmail(), "654321", "NewPassword123!")))
                .isInstanceOf(BadRequestException.class);
        assertThat(code.getAttempts()).isEqualTo(5);
        assertThat(code.getConsumedAt()).isNotNull();
    }

    private PasswordResetService resetService(UserRepository users, PasswordResetOtpRepository codes,
                                               PasswordResetMailService mail) {
        return resetService(users, codes, mail, mock(AccountEmailOutbox.class));
    }

    private PasswordResetService resetService(UserRepository users, PasswordResetOtpRepository codes,
                                               PasswordResetMailService mail, AccountEmailOutbox outbox) {
        var manager = new org.springframework.transaction.support.AbstractPlatformTransactionManager() {
            protected Object doGetTransaction() { return new Object(); }
            protected void doBegin(Object tx, org.springframework.transaction.TransactionDefinition definition) {}
            protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status) {}
            protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus status) {}
        };
        PasswordResetService service = new PasswordResetService(users, codes, encoder, mail, outbox, manager);
        ReflectionTestUtils.setField(service, "expirationMinutes", 10L);
        ReflectionTestUtils.setField(service, "resendCooldownSeconds", 60L);
        ReflectionTestUtils.setField(service, "maxAttempts", 5);
        return service;
    }

    private User user(String rawPassword, long tokenVersion) {
        return User.builder().id(7L).fullName("Test Member").email("member@example.com")
                .passwordHash(encoder.encode(rawPassword)).tokenVersion(tokenVersion)
                .role(User.Role.USER).status(User.Status.ACTIVE).build();
    }
}
