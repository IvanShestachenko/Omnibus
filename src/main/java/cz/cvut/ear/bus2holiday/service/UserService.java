package cz.cvut.ear.bus2holiday.service;

import cz.cvut.ear.bus2holiday.dao.UserRepository;
import cz.cvut.ear.bus2holiday.exception.ForbiddenException;
import cz.cvut.ear.bus2holiday.exception.ResourceNotFoundException;
import cz.cvut.ear.bus2holiday.model.User;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class UserService {

    private final UserRepository userRepo;

    @Transactional(readOnly = true)
    public List<User> findAll() {
        return userRepo.findAll();
    }

    @Transactional(readOnly = true)
    public User findById(Long id) {
        return userRepo.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + id));
    }

    @Transactional
    public User update(
            Long id,
            String firstName,
            String lastName,
            String phone,
            String preferredCurrency,
            String country,
            String avatarData,
            Long currentUserId,
            boolean isAdmin) {
        User user = findById(id);

        if (!user.getId().equals(currentUserId) && !isAdmin) {
            throw new ForbiddenException("You can only update your own profile");
        }

        if (firstName != null) user.setFirstName(firstName);
        if (lastName != null) user.setLastName(lastName);
        
        // Handle empty phone mapping to null to prevent unique constraint failures
        if (phone != null) {
            user.setPhone(phone.isBlank() ? null : phone);
        }
        
        if (preferredCurrency != null) user.setPreferredCurrency(preferredCurrency);
        
        // Handle empty or unlisted country mapping to null
        if (country == null || country.isBlank() || "not_in_list".equals(country)) {
            user.setCountry(null);
        } else {
            user.setCountry(country);
        }
        user.setAvatarData(avatarData);

        return userRepo.save(user);
    }

    @Transactional
    public void delete(Long id, Long currentUserId, boolean callerIsSuperAdmin) {
        User target = findById(id);

        if (target.getId().equals(currentUserId)) {
            throw new ForbiddenException("You cannot delete your own account");
        }

        String targetRole = target.getRoleName();
        if ("super_admin".equals(targetRole)) {
            throw new ForbiddenException("A SUPER_ADMIN account cannot be deleted");
        }

        if (!"passenger".equals(targetRole) && !callerIsSuperAdmin) {
            throw new ForbiddenException(
                    "Deleting a driver or admin account requires SUPER_ADMIN");
        }

        userRepo.delete(target);
    }

    /**
     * Kept package-private for compatibility with service-level callers that already performed
     * their own authorization. HTTP entry points must use the rank-aware overload above.
     */
    @Deprecated
    @Transactional
    void delete(Long id) {
        userRepo.delete(findById(id));
    }
}
