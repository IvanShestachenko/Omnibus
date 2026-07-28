package cz.cvut.ear.bus2holiday.controller;

import cz.cvut.ear.bus2holiday.dto.mapper.UserMapper;
import cz.cvut.ear.bus2holiday.dto.request.UpdateUserRequest;
import cz.cvut.ear.bus2holiday.dto.response.UserResponse;
import cz.cvut.ear.bus2holiday.model.User;
import cz.cvut.ear.bus2holiday.security.SecurityUtils;
import cz.cvut.ear.bus2holiday.service.AdminService;
import cz.cvut.ear.bus2holiday.service.UserService;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;
    private final UserMapper userMapper;
    private final SecurityUtils securityUtils;
    private final AdminService adminService;

    @GetMapping
    @PreAuthorize("hasRole('ROLE_ADMIN')")
    public ResponseEntity<List<UserResponse>> getAllUsers() {
        List<User> users = userService.findAll();
        return ResponseEntity.ok(users.stream().map(userMapper::toResponse).toList());
    }

    @GetMapping("/me")
    public ResponseEntity<UserResponse> getCurrentUser() {
        Long currentUserId = securityUtils.getCurrentUserId();
        User user = userService.findById(currentUserId);
        return ResponseEntity.ok(userMapper.toResponse(user));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasRole('ROLE_ADMIN')")
    public ResponseEntity<UserResponse> getUserById(@PathVariable Long id) {
        User user = userService.findById(id);
        return ResponseEntity.ok(userMapper.toResponse(user));
    }

    @PutMapping("/{id}")
    public ResponseEntity<UserResponse> updateUser(
            @PathVariable Long id, @Valid @RequestBody UpdateUserRequest request) {
        Long currentUserId = securityUtils.getCurrentUserId();
        boolean isAdmin = securityUtils.hasRole("ROLE_ADMIN");

        User updatedUser =
                userService.update(
                        id,
                        request.firstName(),
                        request.lastName(),
                        request.phone(),
                        request.preferredCurrency(),
                        request.country(),
                        request.avatarData(),
                        currentUserId,
                        isAdmin);
        return ResponseEntity.ok(userMapper.toResponse(updatedUser));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ROLE_ADMIN')")
    public ResponseEntity<Void> deleteUser(@PathVariable Long id) {
        Long currentUserId = securityUtils.getCurrentUserId();
        boolean callerIsSuperAdmin = securityUtils.hasRole("ROLE_SUPER_ADMIN");
        userService.delete(id, currentUserId, callerIsSuperAdmin);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/ban")
    @PreAuthorize("hasRole('ROLE_ADMIN')")
    public ResponseEntity<Void> banUser(@PathVariable Long id) {
        adminService.banUser(id, securityUtils.hasRole("ROLE_SUPER_ADMIN"));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/unban")
    @PreAuthorize("hasRole('ROLE_ADMIN')")
    public ResponseEntity<Void> unbanUser(@PathVariable Long id) {
        adminService.unbanUser(id, securityUtils.hasRole("ROLE_SUPER_ADMIN"));
        return ResponseEntity.noContent().build();
    }
}
