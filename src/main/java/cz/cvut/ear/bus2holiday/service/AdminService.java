package cz.cvut.ear.bus2holiday.service;

import com.github.benmanes.caffeine.cache.Cache;

import cz.cvut.ear.bus2holiday.dao.UserRepository;
import cz.cvut.ear.bus2holiday.exception.ForbiddenException;
import cz.cvut.ear.bus2holiday.exception.ResourceNotFoundException;
import cz.cvut.ear.bus2holiday.model.User;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Banning a plain user is an ordinary Admin action; banning a Driver or Admin/SuperAdmin account
 * is restricted to SUPER_ADMIN (see the use-case diagram's split between "Ban User account" and
 * "Ban Driver / Admin account").
 */
@Service
public class AdminService {

    private final UserRepository userRepository;
    private final Cache<Long, Boolean> bannedUsersCache;

    public AdminService(UserRepository userRepository, Cache<Long, Boolean> bannedUsersCache) {
        this.userRepository = userRepository;
        this.bannedUsersCache = bannedUsersCache;
    }

    @Transactional
    public void banUser(Long targetId, boolean callerIsSuperAdmin) {
        User target = findUser(targetId);
        requireAuthorityOver(target, callerIsSuperAdmin, "Banning");
        target.ban();
        userRepository.save(target);
        bannedUsersCache.put(targetId, Boolean.TRUE);
    }

    @Transactional
    public void unbanUser(Long targetId, boolean callerIsSuperAdmin) {
        User target = findUser(targetId);
        requireAuthorityOver(target, callerIsSuperAdmin, "Unbanning");
        target.unban();
        userRepository.save(target);
        bannedUsersCache.invalidate(targetId);
    }

    private void requireAuthorityOver(User target, boolean callerIsSuperAdmin, String action) {
        if (!"passenger".equals(target.getRoleName()) && !callerIsSuperAdmin) {
            throw new ForbiddenException(action + " a driver or admin account requires SUPER_ADMIN");
        }
    }

    private User findUser(Long id) {
        return userRepository
                .findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + id));
    }
}
