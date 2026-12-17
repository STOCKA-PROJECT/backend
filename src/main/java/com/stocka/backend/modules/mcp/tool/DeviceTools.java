package com.stocka.backend.modules.mcp.tool;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import com.stocka.backend.modules.common.schema.Param;
import com.stocka.backend.modules.devices.dto.DeviceResponseDto;
import com.stocka.backend.modules.devices.dto.DeviceUsageStatsDto;
import com.stocka.backend.modules.devices.entity.Device;
import com.stocka.backend.modules.devices.service.DeviceService;
import com.stocka.backend.modules.devices.service.DeviceUsageService;
import com.stocka.backend.modules.mcp.tool.support.OrgAccess;
import com.stocka.backend.modules.oauth.OAuthScope;
import com.stocka.backend.modules.organizations.entity.Organization;

/**
 * Players (private feature of administrator-owned organizations): the registered Raspberry Pi
 * devices and what the public did with their push button. Read-only: registering a player hands
 * out a heartbeat token, which stays in the web application.
 */
@Component
public class DeviceTools implements ToolSource {

    public record OrgInput(@Param(value = "Organization slug", required = true) String org) {
    }

    public record DevicesResult(@Param("Players") List<DeviceResponseDto> items) {
    }

    public record UsageInput(
            @Param(value = "Organization slug", required = true) String org,
            @Param(value = "Device id, from devices_list", required = true) Integer deviceId,
            @Param("First day of the period, YYYY-MM-DD (default: 30 days ending at to)") String from,
            @Param("Last day of the period, included, YYYY-MM-DD (default: today)") String to,
            @Param("IANA time zone the days and hours are counted in (default: Europe/Madrid)") String zone,
            @Param("Seconds without a press after which the next press counts as a new visit (default 20, at most 3600)") Integer visitGapSeconds) {
    }

    private final OrgAccess access;
    private final DeviceService devices;
    private final DeviceUsageService usage;

    public DeviceTools(OrgAccess access, DeviceService devices, DeviceUsageService usage) {
        this.access = access;
        this.devices = devices;
        this.usage = usage;
    }

    @Override
    public List<ToolDefinition<?>> tools() {
        return List.of(
                ToolDefinition.of("devices_list",
                        "Players (Raspberry Pi) registered in the organization: name, whether they are online, "
                                + "the show they are running and their last alerts. The PIN is never included.",
                        OrgInput.class, OAuthScope.READ, ToolHints.READ, this::listDevices).returning(DevicesResult.class),
                ToolDefinition.of("device_usage_stats",
                        "What the public did with the push button of a player over a period: presses, shows started, "
                                + "presses while the show was running and at which moment of the show, how long the button "
                                + "was held, estimated visits (a push button cannot tell people apart: presses closer than "
                                + "visitGapSeconds are one visit), and the breakdown per day, per hour and per weekday. "
                                + "Events whose time is not reliable count in the totals but not in the per-hour figures.",
                        UsageInput.class, OAuthScope.READ, ToolHints.READ, this::usageStats)
                        .returning(DeviceUsageStatsDto.class));
    }

    private DevicesResult listDevices(ToolCall<OrgInput> call) {
        Organization org = access.readHardware(call.caller(), call.input().org());
        List<DeviceResponseDto> out = new ArrayList<>();
        for (Device device : devices.listAll(org.getId())) {
            out.add(devices.toResponse(device));
        }
        return new DevicesResult(out);
    }

    private DeviceUsageStatsDto usageStats(ToolCall<UsageInput> call) {
        UsageInput in = call.input();
        Organization org = access.readHardware(call.caller(), in.org());
        Device device = devices.findInOrg(org.getId(), in.deviceId());
        String gap = in.visitGapSeconds() == null ? null : String.valueOf(in.visitGapSeconds());
        return usage.stats(device, usage.query(in.from(), in.to(), in.zone(), gap));
    }
}
