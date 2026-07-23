package cz.cvut.ear.bus2holiday.dto.response;

public record UserResponse(
        Long id,
        String email,
        String firstName,
        String lastName,
        String phone,
        String preferredCurrency,
        String country,
        String avatarData,
        String role) {}
