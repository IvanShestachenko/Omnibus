package cz.cvut.ear.bus2holiday.service;

import cz.cvut.ear.bus2holiday.dao.UserRepository;
import cz.cvut.ear.bus2holiday.dto.mapper.UserMapper;
import cz.cvut.ear.bus2holiday.dto.request.LoginRequest;
import cz.cvut.ear.bus2holiday.dto.request.RegisterRequest;
import cz.cvut.ear.bus2holiday.dto.response.AuthResponse;
import cz.cvut.ear.bus2holiday.model.Passenger;
import cz.cvut.ear.bus2holiday.model.User;
import cz.cvut.ear.bus2holiday.security.JwtIssuer;

import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
/**
 * Registration and login — the only place tokens are issued.
 *
 * <p>Core holds the RSA private key and is therefore the single issuer; the Gateway and the Payment
 * Service carry only the public key and can verify but never mint. A token embeds the user ID
 * alongside the subject so downstream services can identify the caller without a lookup back here.
 *
 * <p>Registration signs the user in immediately rather than redirecting to a login form: the
 * password was just supplied and re-asking for it adds a step without adding assurance.
 *
 * <p>Two fields are normalised to {@code null} rather than stored empty. A blank phone number would
 * otherwise collide on the unique constraint the moment a second user also left it blank, and an
 * unlisted country is recorded as absent instead of as text the rest of the system cannot interpret.
 * Currency is derived from the country when the client does not choose one.
 *
 * <p>Note that a token, once issued, stays cryptographically valid for its full lifetime — banning
 * an account cannot revoke it. That is what
 * {@link cz.cvut.ear.bus2holiday.security.revocation.AccountRevocationCache} exists to handle.
 */
public class AuthService {

    private final AuthenticationManager authenticationManager;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtIssuer jwtIssuer;
    private final UserMapper userMapper;

    public AuthService(
            AuthenticationManager authenticationManager,
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtIssuer jwtIssuer,
            UserMapper userMapper) {
        this.authenticationManager = authenticationManager;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtIssuer = jwtIssuer;
        this.userMapper = userMapper;
    }

    public AuthResponse login(LoginRequest request) {
        Authentication authentication =
                authenticationManager.authenticate(
                        new UsernamePasswordAuthenticationToken(
                                request.email(), request.password()));

        SecurityContextHolder.getContext().setAuthentication(authentication);

        User user =
                userRepository
                        .findByEmail(request.email())
                        .orElseThrow(() -> new IllegalStateException("User not found after auth"));
        String jwt = jwtIssuer.generateToken(authentication, user.getId());
        return new AuthResponse(jwt, userMapper.toResponse(user));
    }

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        if (userRepository.findByEmail(request.email()).isPresent()) {
            throw new IllegalArgumentException("Email already exists");
        }

        User user = new Passenger();
        user.setFirstName(request.firstName());
        user.setLastName(request.lastName());
        user.setEmail(request.email());
        
        // Save phone as null if blank to avoid violating unique constraint
        user.setPhone(request.phone() == null || request.phone().isBlank() ? null : request.phone());
        user.setPasswordHash(passwordEncoder.encode(request.password()));

        // Map country to currency if currency is not specified
        String currency = request.preferredCurrency();
        if (currency == null || currency.isBlank()) {
            if ("Ukraine".equals(request.country())) {
                currency = "UAH";
            } else if ("Czech Republic".equals(request.country())) {
                currency = "CZK";
            } else if ("United Kingdom".equals(request.country())) {
                currency = "GBP";
            } else {
                currency = "EUR";
            }
        }
        user.setPreferredCurrency(currency);

        // Save country as null if blank or unlisted
        String country = request.country();
        if (country == null || country.isBlank() || "not_in_list".equals(country)) {
            country = null;
        }
        user.setCountry(country);
        user.setAvatarData(request.avatarData());

        userRepository.saveAndFlush(user);

        // Authenticate immediately after register
        Authentication authentication =
                authenticationManager.authenticate(
                        new UsernamePasswordAuthenticationToken(
                                request.email(), request.password()));

        SecurityContextHolder.getContext().setAuthentication(authentication);
        String jwt = jwtIssuer.generateToken(authentication, user.getId());

        return new AuthResponse(jwt, userMapper.toResponse(user));
    }
}
