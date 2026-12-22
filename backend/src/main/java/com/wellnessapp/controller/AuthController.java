package com.wellnessapp.controller;
import com.wellnessapp.dto.auth.*;
import com.wellnessapp.service.AuthService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
@RestController @RequestMapping("/api/auth") @RequiredArgsConstructor public class AuthController {
    private final AuthService auth;
    private final com.wellnessapp.security.AuthThrottle throttle;
    private final tools.jackson.databind.ObjectMapper mapper;
    private final com.wellnessapp.service.PasswordResetService passwordResets;
    private final com.wellnessapp.service.EmailVerificationService emailVerification;
    private final jakarta.validation.Validator validator;
    @PostMapping("/login") AuthResponse login(@Valid @RequestBody LoginRequest request) {
        throttle.check("login", request.email());
        return auth.login(request);
    }
    @PostMapping("/register") ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest request) {
        throttle.check("register", request.email());
        return ResponseEntity.status(HttpStatus.CREATED).body(auth.register(request));
    }
    @PostMapping(value = "/register", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<AuthResponse> registerWithPhoto(@RequestPart("profile") String metadata,
            @RequestPart(value = "image", required = false) org.springframework.web.multipart.MultipartFile image) {
        RegisterRequest request;
        try { request = mapper.readValue(metadata, RegisterRequest.class); }
        catch (tools.jackson.core.JacksonException e) { throw new com.wellnessapp.exception.BadRequestException("Invalid registration details"); }
        var violations = validator.validate(request);
        if (!violations.isEmpty()) throw new com.wellnessapp.exception.BadRequestException(violations.iterator().next().getMessage());
        throttle.check("register", request.email());
        return ResponseEntity.status(HttpStatus.CREATED).body(auth.register(request, image));
    }
    @PostMapping("/forgot-password") MessageResponse forgotPassword(@Valid @RequestBody ForgotPasswordRequest request) {
        throttle.check("forgot", request.email());
        return passwordResets.request(request);
    }
    @PostMapping("/reset-password") MessageResponse resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        throttle.check("reset", request.email());
        return passwordResets.reset(request);
    }
    @PostMapping("/verify-email") MessageResponse verifyEmail(@Valid @RequestBody VerifyEmailRequest request) {
        throttle.check("verify", request.email());
        return emailVerification.verify(request);
    }
    @PostMapping("/resend-verification") MessageResponse resendVerification(@Valid @RequestBody ForgotPasswordRequest request) {
        throttle.check("resend", request.email());
        return emailVerification.resend(request);
    }
}
