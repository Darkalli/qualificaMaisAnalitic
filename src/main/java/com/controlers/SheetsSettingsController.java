package com.controlers;

import com.sheets.services.SheetsSettingsService;
import com.sheets.services.SheetsSettingsService.Settings;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/sheets/settings")
@PreAuthorize("hasRole('ADMIN')")
public class SheetsSettingsController {
    private final SheetsSettingsService settingsService;

    public SheetsSettingsController(SheetsSettingsService settingsService) {
        this.settingsService = settingsService;
    }

    @GetMapping
    public Settings current() {
        return settingsService.current();
    }

    @PutMapping
    public Settings save(@RequestBody Settings settings) {
        return settingsService.save(settings);
    }
}
