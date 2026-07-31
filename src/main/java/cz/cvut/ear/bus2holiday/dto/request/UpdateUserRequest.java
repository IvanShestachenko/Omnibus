package cz.cvut.ear.bus2holiday.dto.request;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record UpdateUserRequest(
        @Size(min = 2, max = 100) String firstName,
        @Size(min = 2, max = 100) String lastName,
        @Size(max = 20)
                @Pattern(
                        regexp = "^$|^\\+?[0-9 ()-]{7,20}$",
                        message = "must be a valid phone number")
                String phone,
        @Pattern(
                        regexp = "^(EUR|CZK|USD|UAH|GBP)$",
                        message = "must be one of EUR, CZK, USD, UAH, or GBP")
                String preferredCurrency,
        @Size(max = 100) String country,
        @Size(max = 2_000_000) String avatarData) {}
