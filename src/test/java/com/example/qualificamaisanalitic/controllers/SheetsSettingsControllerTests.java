package com.example.qualificamaisanalitic.controllers;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.sheets.spreadsheet-id=initial-sheet")
@ActiveProfiles("test")
@Transactional
class SheetsSettingsControllerTests {
    private static final String PATH = "/api/sheets/settings";
    @Autowired private WebApplicationContext context;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void adminCanReadDefaultsAndSaveNewSettings() throws Exception {
        var admin = user("admin").roles("ADMIN");
        mvc.perform(get(PATH).with(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.spreadsheetId").value("initial-sheet"));

        mvc.perform(put(PATH).with(admin).contentType(APPLICATION_JSON)
                        .content("""
                                {"enabled": true, "spreadsheetId": " new_sheet-1 "}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.spreadsheetId").value("new_sheet-1"));

        mvc.perform(get(PATH).with(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.spreadsheetId").value("new_sheet-1"));

        mvc.perform(put(PATH).with(admin).contentType(APPLICATION_JSON)
                        .content("""
                                {"enabled": false, "spreadsheetId": ""}
                                """))
                .andExpect(status().isOk());
        mvc.perform(get(PATH).with(admin))
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.spreadsheetId").value(""));

        mvc.perform(put(PATH).with(admin).contentType(APPLICATION_JSON)
                        .content("""
                                {"enabled": true, "spreadsheetId": ""}
                                """))
                .andExpect(status().isBadRequest());
        mvc.perform(get(PATH).with(admin))
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.spreadsheetId").value(""));
    }

    @Test
    void settingsAreRestrictedToAdmins() throws Exception {
        var agent = user("agent").roles("AGENT");
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH).with(agent)).andExpect(status().isForbidden());
        mvc.perform(put(PATH).with(agent).contentType(APPLICATION_JSON)
                        .content("""
                                {"enabled": true, "spreadsheetId": "another-sheet"}
                                """))
                .andExpect(status().isForbidden());
    }
}
