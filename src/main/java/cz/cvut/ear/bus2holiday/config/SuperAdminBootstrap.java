package cz.cvut.ear.bus2holiday.config;

import cz.cvut.ear.bus2holiday.dao.SuperAdminRepository;
import cz.cvut.ear.bus2holiday.dao.UserRepository;
import cz.cvut.ear.bus2holiday.model.SuperAdmin;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates the first SuperAdmin on an empty database.
 *
 * <p>Every administrative endpoint requires {@code ROLE_ADMIN}, and the only public registration
 * path creates a Passenger — so without this a freshly migrated database has no way to reach the
 * administrative surface at all, short of hand-written SQL.
 *
 * <p>Three properties keep it safe to leave enabled in any environment:
 *
 * <ul>
 *   <li>It is opt-in. With no credentials configured it does nothing.
 *   <li>It is idempotent. If any SuperAdmin already exists it does nothing, so a restart cannot
 *       resurrect an account that was deliberately removed or re-seed one after a password change.
 *   <li>It never modifies an existing account. An email collision aborts the bootstrap rather than
 *       promoting whoever owns that address.
 * </ul>
 */
@Component
public class SuperAdminBootstrap implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(SuperAdminBootstrap.class);

    private static final int MINIMUM_PASSWORD_LENGTH = 12;

    private final SuperAdminRepository superAdminRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final String email;
    private final String password;
    private final String firstName;
    private final String lastName;

    public SuperAdminBootstrap(
            SuperAdminRepository superAdminRepository,
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            @Value("${app.bootstrap.super-admin.email:}") String email,
            @Value("${app.bootstrap.super-admin.password:}") String password,
            @Value("${app.bootstrap.super-admin.first-name:System}") String firstName,
            @Value("${app.bootstrap.super-admin.last-name:Administrator}") String lastName) {
        this.superAdminRepository = superAdminRepository;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.email = email;
        this.password = password;
        this.firstName = firstName;
        this.lastName = lastName;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (email.isBlank() || password.isBlank()) {
            LOG.debug("SuperAdmin bootstrap skipped: no credentials configured");
            return;
        }

        if (password.length() < MINIMUM_PASSWORD_LENGTH) {
            // Refusing is safer than creating a weak administrator: this account outranks every
            // other role and the endpoint that would let an operator strengthen it is itself
            // behind ROLE_ADMIN.
            LOG.error(
                    "SuperAdmin bootstrap aborted: password must contain at least {} characters",
                    MINIMUM_PASSWORD_LENGTH);
            return;
        }

        if (superAdminRepository.count() > 0) {
            LOG.debug("SuperAdmin bootstrap skipped: a SuperAdmin already exists");
            return;
        }

        String normalisedEmail = email.trim().toLowerCase();
        if (userRepository.findByEmail(normalisedEmail).isPresent()) {
            LOG.error(
                    "SuperAdmin bootstrap aborted: {} already belongs to another account",
                    normalisedEmail);
            return;
        }

        SuperAdmin superAdmin = new SuperAdmin();
        superAdmin.setEmail(normalisedEmail);
        superAdmin.setFirstName(firstName);
        superAdmin.setLastName(lastName);
        superAdmin.setPasswordHash(passwordEncoder.encode(password));
        superAdmin.setPreferredCurrency("EUR");
        superAdminRepository.save(superAdmin);

        LOG.atWarn()
                .addKeyValue("event.action", "super_admin_bootstrapped")
                .addKeyValue("user.email", normalisedEmail)
                .log(
                        "Created the initial SuperAdmin from configuration. Change this password"
                                + " and clear the bootstrap credentials once you have signed in.");
    }
}
