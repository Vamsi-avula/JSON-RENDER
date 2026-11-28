package com.wms.platform.pilot;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("dev & !prod")
@RequestMapping("/api/v1/pilot/lpn-entry/versions")
class LpnEntryPilotEndpoint {
    private static final Logger log = LoggerFactory.getLogger(LpnEntryPilotEndpoint.class);
    private static final int MAX_CAPTURE_BYTES = 64 * 1024;
    private final LpnEntryPilot pilot;

    LpnEntryPilotEndpoint(LpnEntryPilot pilot) {
        this.pilot = pilot;
    }

    @GetMapping("/{versionId}")
    ResponseEntity<LpnEntryPilot.SavedConfiguration> version(@PathVariable long versionId) {
        return ResponseEntity.of(pilot.find(versionId));
    }

    @Bean
    ApplicationRunner importLpnCapture(LpnEntryPilot service, ObjectMapper json,
                                       @Value("${wms.pilot.capture-file:}") String file) {
        return args -> {
            if (file.isBlank()) {
                return;
            }
            JsonNode capture;
            try (InputStream input = Files.newInputStream(Path.of(file))) {
                byte[] payload = input.readNBytes(MAX_CAPTURE_BYTES + 1);
                if (payload.length > MAX_CAPTURE_BYTES) {
                    throw new IllegalArgumentException("LPN capture must be at most 64 KiB.");
                }
                capture = json.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(payload);
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IllegalArgumentException("LPN capture file contains invalid JSON.");
            }
            var saved = service.importCapture(capture);
            log.info("LPN pilot capture {} is stored as configuration version {}.",
                saved.captureId(), saved.versionId());
        };
    }
}
