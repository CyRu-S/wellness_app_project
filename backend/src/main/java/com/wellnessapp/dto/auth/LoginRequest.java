package com.wellnessapp.dto.auth;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
public record LoginRequest(@NotBlank @Email @jakarta.validation.constraints.Size(max = 180) String email, @NotBlank String password) {}

