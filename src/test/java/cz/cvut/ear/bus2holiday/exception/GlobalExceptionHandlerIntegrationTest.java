package cz.cvut.ear.bus2holiday.exception;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import cz.cvut.ear.bus2holiday.TestContainerConfig;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * The handler ends in a catch-all {@code @ExceptionHandler(Exception.class)}. Spring signals an
 * unmatched path and an unsupported verb as exceptions, so without explicit mappings both were
 * answered with 500 and a full stack trace in the logs. These tests pin the status codes.
 */
@SpringBootTest
@Transactional
@AutoConfigureMockMvc
public class GlobalExceptionHandlerIntegrationTest extends TestContainerConfig {

    @Autowired private MockMvc mockMvc;

    @Test
    @WithMockUser
    public void unknownPath_ShouldReturnNotFound_NotServerError() throws Exception {
        mockMvc.perform(get("/api/this-endpoint-does-not-exist")).andExpect(status().isNotFound());
    }

    @Test
    @WithMockUser
    public void unknownNestedPath_ShouldReturnNotFound_NotServerError() throws Exception {
        mockMvc.perform(get("/api/reservations/1/no-such-action")).andExpect(status().isNotFound());
    }

    @Test
    @WithMockUser
    public void unsupportedMethod_ShouldReturnMethodNotAllowedWithAllowHeader() throws Exception {
        mockMvc.perform(
                        put("/api/terminals")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().exists("Allow"));
    }
}
