package edu.softwarelab.starter.controller;

import edu.softwarelab.starter.dto.SimulatorConfigDto;
import edu.softwarelab.starter.service.SimulatorConfigService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * اندپوینت پیکربندی شبیه‌ساز تسویه S5 مطابق STL-FR-08 و STL-FR-09.
 */
@CrossOrigin(origins = "*")
@RestController
@RequestMapping("/api/v1/simulator/config")
public class SimulatorController {

    private final SimulatorConfigService configService;

    public SimulatorController(SimulatorConfigService configService) {
        this.configService = configService;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SimulatorConfigDto> getConfig() {
        return ResponseEntity.ok(configService.getConfig());
    }

    @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SimulatorConfigDto> updateConfig(@RequestBody(required = false) SimulatorConfigDto request) {
        return ResponseEntity.ok(configService.updateConfig(request));
    }
}
