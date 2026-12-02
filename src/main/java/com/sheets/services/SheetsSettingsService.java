package com.sheets.services;

import com.sheets.config.SheetsProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class SheetsSettingsService {
    private final JdbcTemplate jdbc;
    private final SheetsProperties defaults;

    public SheetsSettingsService(JdbcTemplate jdbc, SheetsProperties defaults) {
        this.jdbc = jdbc;
        this.defaults = defaults;
    }

    public Settings current() {
        return jdbc.queryForObject("""
                SELECT enabled, spreadsheet_id FROM sheets_collection_settings WHERE id = 1
                """, (row, index) -> {
            Boolean enabled = row.getObject("enabled", Boolean.class);
            String spreadsheetId = row.getString("spreadsheet_id");
            return new Settings(enabled != null ? enabled : defaults.isCheckEnabled(),
                    spreadsheetId != null ? spreadsheetId : defaults.getSpreadsheetId());
        });
    }

    public Settings save(Settings settings) {
        if (settings.enabled() == null || settings.spreadsheetId() == null) {
            throw new IllegalArgumentException("Informe o estado da coleta e o ID da planilha.");
        }
        String spreadsheetId = settings.spreadsheetId().strip();
        if ((settings.enabled() || !spreadsheetId.isEmpty()) && !spreadsheetId.matches("[A-Za-z0-9_-]{1,255}")) {
            throw new IllegalArgumentException("Informe um ID de planilha válido.");
        }
        int updated = jdbc.update("""
                UPDATE sheets_collection_settings SET enabled = ?, spreadsheet_id = ? WHERE id = 1
                """, settings.enabled(), spreadsheetId);
        if (updated != 1) {
            throw new IllegalStateException("O registro de configurações de coleta está ausente.");
        }
        return new Settings(settings.enabled(), spreadsheetId);
    }

    public record Settings(Boolean enabled, String spreadsheetId) {
    }
}
