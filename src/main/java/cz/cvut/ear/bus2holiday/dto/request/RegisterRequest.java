package cz.cvut.ear.bus2holiday.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank @Size(min = 2, max = 100) String firstName,
        @NotBlank @Size(min = 2, max = 100) String lastName,
        @NotBlank @Email @Size(max = 255) String email,
        @NotBlank @Size(min = 8, max = 72) String password,
        @Size(max = 20)
                @Pattern(
                        regexp = "^$|^\\+?[0-9 ()-]{7,20}$",
                        message = "must be a valid phone number")
                String phone,
        @Pattern(
                        regexp = "^$|^(EUR|CZK|USD|UAH|GBP)$",
                        message = "must be one of EUR, CZK, USD, UAH, or GBP")
                String preferredCurrency,
        @Size(max = 100) String country,
        @Size(max = 2_000_000) String avatarData) {}
