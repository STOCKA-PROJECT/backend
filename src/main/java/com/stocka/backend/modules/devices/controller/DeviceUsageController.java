package com.stocka.backend.modules.devices.controller;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import com.stocka.backend.modules.devices.dto.DeviceUsageStatsDto;
import com.stocka.backend.modules.devices.entity.Device;
import com.stocka.backend.modules.devices.report.UsageReportWriter;
import com.stocka.backend.modules.devices.service.DeviceService;
import com.stocka.backend.modules.devices.service.DeviceUsageService;
import com.stocka.backend.modules.devices.service.DeviceUsageService.Query;
import com.stocka.backend.modules.devices.service.DeviceUsageService.Report;
import com.stocka.backend.modules.organizations.service.OrganizationResolver;

/**
 * Usage statistics of a player, for the device page of the frontend: what the public did with the
 * push button over a period ({@code GET .../usage}) and the same as an Excel report with every
 * event and its charts ({@code GET .../usage/export}). Any member of the organization may read
 * them, with the same gating as the device list ({@code @orgSecurity.canReadPorts}).
 *
 * <p>Both take the same optional parameters: {@code from} and {@code to} ({@code YYYY-MM-DD} days,
 * inclusive; the last 30 days by default), {@code zone} (time zone the days and hours are counted in,
 * {@code stocka.devices.usage.zone} by default) and {@code visitGap} (seconds without a press that
 * end a visit, 20 by default).
 */
@RestController
@RequestMapping("/organizations/{orgSlug}/devices/{id}/usage")
public class DeviceUsageController {
    private static final MediaType XLSX = MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final DeviceService deviceService;
    private final DeviceUsageService usageService;
    private final UsageReportWriter reportWriter;
    private final OrganizationResolver orgResolver;

    public DeviceUsageController(DeviceService deviceService, DeviceUsageService usageService, UsageReportWriter reportWriter,
                                 OrganizationResolver orgResolver) {
        this.deviceService = deviceService;
        this.usageService = usageService;
        this.reportWriter = reportWriter;
        this.orgResolver = orgResolver;
    }

    /**
     * The usage statistics of the device over a period.
     *
     * @return 200; 400 {@code devices.usage_range_invalid}, {@code devices.usage_zone_invalid} or
     *         {@code devices.usage_gap_invalid}; 404 {@code devices.not_found}
     */
    @GetMapping
    @PreAuthorize("@orgSecurity.canReadPorts(#orgSlug, principal)")
    public ResponseEntity<DeviceUsageStatsDto> stats(
            @PathVariable String orgSlug,
            @PathVariable Integer id,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String zone,
            @RequestParam(required = false) String visitGap
    ) {
        Device device = device(orgSlug, id);
        return ResponseEntity.ok(usageService.stats(device, usageService.query(from, to, zone, visitGap)));
    }

    /**
     * The Excel report of the period: totals, tables, charts and one row per event.
     *
     * @return 200 {@code .xlsx} as an attachment; the same 400 and 404 as {@link #stats}; 422
     *         {@code devices.usage_too_large} when the period has too many events for one report
     */
    @GetMapping("/export")
    @PreAuthorize("@orgSecurity.canReadPorts(#orgSlug, principal)")
    public ResponseEntity<StreamingResponseBody> export(
            @PathVariable String orgSlug,
            @PathVariable Integer id,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String zone,
            @RequestParam(required = false) String visitGap
    ) {
        Device device = device(orgSlug, id);
        Query query = usageService.query(from, to, zone, visitGap);
        Report report = usageService.report(device, query);
        LocalDateTime now = LocalDateTime.now(query.zone());
        StreamingResponseBody body = out -> reportWriter.write(report, now, out);
        String fileName = device.getName() + "-us-" + query.from() + "_" + query.to() + ".xlsx";
        return ResponseEntity.ok()
                .contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(fileName.replace('/', '_'), StandardCharsets.UTF_8).build().toString())
                .body(body);
    }

    private Device device(String orgSlug, Integer id) {
        return deviceService.findInOrg(orgResolver.requireCurrent(orgSlug).getId(), id);
    }
}
