package cz.cvut.ear.bus2holiday.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;

import cz.cvut.ear.bus2holiday.TestContainerConfig;
import cz.cvut.ear.bus2holiday.dao.UserRepository;
import cz.cvut.ear.bus2holiday.dto.request.LoginRequest;
import cz.cvut.ear.bus2holiday.dto.request.UpdateUserRequest;
import cz.cvut.ear.bus2holiday.dto.response.AuthResponse;
import cz.cvut.ear.bus2holiday.model.Admin;
import cz.cvut.ear.bus2holiday.model.Passenger;
import cz.cvut.ear.bus2holiday.model.SuperAdmin;
import cz.cvut.ear.bus2holiday.model.User;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
@AutoConfigureMockMvc
public class UserControllerIntegrationTest extends TestContainerConfig {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepo;
    @Autowired private PasswordEncoder passwordEncoder;

    private String userToken;
    private String adminToken;
    private String superAdminToken;
    private User testUser;
    private User adminUser;
    private User otherAdminUser;

    @BeforeEach
    void setUp() throws Exception {
        userRepo.deleteAll();

        testUser = new Passenger();
        testUser.setEmail("user@test.com");
        testUser.setPasswordHash(passwordEncoder.encode("password123"));
        testUser.setFirstName("Regular");
        testUser.setLastName("User");
        testUser = userRepo.save(testUser);

        adminUser = new Admin();
        adminUser.setEmail("admin@test.com");
        adminUser.setPasswordHash(passwordEncoder.encode("admin123"));
        adminUser.setFirstName("Admin");
        adminUser.setLastName("User");
        adminUser = userRepo.save(adminUser);

        otherAdminUser = new Admin();
        otherAdminUser.setEmail("otheradmin@test.com");
        otherAdminUser.setPasswordHash(passwordEncoder.encode("other123"));
        otherAdminUser.setFirstName("Other");
        otherAdminUser.setLastName("Admin");
        otherAdminUser = userRepo.save(otherAdminUser);

        User superAdminUser = new SuperAdmin();
        superAdminUser.setEmail("superadmin@test.com");
        superAdminUser.setPasswordHash(passwordEncoder.encode("super123"));
        superAdminUser.setFirstName("Super");
        superAdminUser.setLastName("Admin");
        userRepo.save(superAdminUser);

        userToken = loginAndGetToken("user@test.com", "password123");
        adminToken = loginAndGetToken("admin@test.com", "admin123");
        superAdminToken = loginAndGetToken("superadmin@test.com", "super123");
    }

    private String loginAndGetToken(String email, String password) throws Exception {
        MvcResult result =
                mockMvc.perform(
                                post("/api/auth/login")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        new LoginRequest(email, password))))
                        .andExpect(status().isOk())
                        .andReturn();
        AuthResponse authResponse =
                objectMapper.readValue(
                        result.getResponse().getContentAsString(), AuthResponse.class);
        return "Bearer " + authResponse.accessToken();
    }

    @Test
    void getMe_ShouldReturnCurrentUser() throws Exception {
        mockMvc.perform(get("/api/users/me").header("Authorization", userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("user@test.com"))
                .andExpect(jsonPath("$.firstName").value("Regular"));
    }

    @Test
    void getAllUsers_AsAdmin_ShouldSucceed() throws Exception {
        mockMvc.perform(get("/api/users").header("Authorization", adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(4));
    }

    @Test
    void getAllUsers_AsRegularUser_ShouldFail403() throws Exception {
        mockMvc.perform(get("/api/users").header("Authorization", userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void updateSelf_ShouldSucceed() throws Exception {
        UpdateUserRequest request = new UpdateUserRequest("NewFirst", "NewLast", "+420111222333", null, null, null);

        mockMvc.perform(
                        put("/api/users/" + testUser.getId())
                                .header("Authorization", userToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.firstName").value("NewFirst"))
                .andExpect(jsonPath("$.lastName").value("NewLast"))
                .andExpect(jsonPath("$.phone").value("+420111222333"));
    }

    @Test
    void updateOtherUser_AsRegular_ShouldFail403() throws Exception {
        UpdateUserRequest request = new UpdateUserRequest("Hacker", "Attack", null, null, null, null);

        mockMvc.perform(
                        put("/api/users/" + adminUser.getId())
                                .header("Authorization", userToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden());
    }

    @Test
    void updateOtherUser_AsAdmin_ShouldSucceed() throws Exception {
        UpdateUserRequest request = new UpdateUserRequest("AdminEdited", null, null, null, null, null);

        mockMvc.perform(
                        put("/api/users/" + testUser.getId())
                                .header("Authorization", adminToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.firstName").value("AdminEdited"));
    }

    @Test
    void updateOtherUser_AsSuperAdmin_ShouldSucceed() throws Exception {
        // Regression test: SecurityUtils.hasRole("ROLE_ADMIN") used to compare the JWT's literal
        // authority string, so a super-admin (whose token only ever carries ROLE_SUPER_ADMIN) was
        // wrongly denied here even though @PreAuthorize("hasRole('ROLE_ADMIN')") elsewhere already
        // let them through via the RoleHierarchy.
        UpdateUserRequest request = new UpdateUserRequest("SuperEdited", null, null, null, null, null);

        mockMvc.perform(
                        put("/api/users/" + testUser.getId())
                                .header("Authorization", superAdminToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.firstName").value("SuperEdited"));
    }

    @Test
    void deleteUser_AsAdmin_ShouldSucceed() throws Exception {
        mockMvc.perform(
                        delete("/api/users/" + testUser.getId())
                                .header("Authorization", adminToken))
                .andExpect(status().isNoContent());

        assertEquals(3, userRepo.count());
    }

    @Test
    void deleteUser_AsRegular_ShouldFail403() throws Exception {
        mockMvc.perform(
                        delete("/api/users/" + adminUser.getId())
                                .header("Authorization", userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void banUser_AsAdmin_ShouldRejectTheirExistingToken() throws Exception {
        mockMvc.perform(
                        post("/api/users/" + testUser.getId() + "/ban")
                                .header("Authorization", adminToken))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/users/me").header("Authorization", userToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void banAdminAccount_AsPlainAdmin_ShouldFail403() throws Exception {
        mockMvc.perform(
                        post("/api/users/" + otherAdminUser.getId() + "/ban")
                                .header("Authorization", adminToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void banAdminAccount_AsSuperAdmin_ShouldSucceed() throws Exception {
        mockMvc.perform(
                        post("/api/users/" + otherAdminUser.getId() + "/ban")
                                .header("Authorization", superAdminToken))
                .andExpect(status().isNoContent());
    }

    @Test
    void unbanUser_ShouldRestoreAccessForExistingToken() throws Exception {
        mockMvc.perform(
                        post("/api/users/" + testUser.getId() + "/ban")
                                .header("Authorization", adminToken))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/users/me").header("Authorization", userToken))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(
                        post("/api/users/" + testUser.getId() + "/unban")
                                .header("Authorization", adminToken))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/users/me").header("Authorization", userToken))
                .andExpect(status().isOk());
    }
}
