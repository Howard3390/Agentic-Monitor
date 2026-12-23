package com.agentic.monitor.api;

import com.agentic.monitor.inventory.AssetRegistry;
import com.agentic.monitor.probe.ProbeKind;
import com.agentic.monitor.probe.ProbeOutcome;
import com.agentic.monitor.probe.ProbeService;
import com.agentic.monitor.units.CapacityFormatter;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 显式单次只读探测（对应旧 --probe）：仅本机操作者主动调用，不注册为模型工具、不调用 LLM。
 * 复用资产校验、限流、并发闸门、超时与观测审计。
 */
@RestController
@RequestMapping("/api/assets")
public class ProbeController {

    private final ProbeService probeService;
    private final AssetRegistry assetRegistry;

    public ProbeController(ProbeService probeService, AssetRegistry assetRegistry) {
        this.probeService = probeService;
        this.assetRegistry = assetRegistry;
    }

    @PostMapping("/{asset}/probes/{kind}")
    public Map<String, Object> probe(@PathVariable String asset, @PathVariable String kind) {
        ProbeKind probeKind = ProbeKind.fromApiName(kind);
        if (probeKind == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_probe_kind", "kind 只支持 snmp、docker、mysql");
        }
        ProbeOutcome outcome = probeService.run(asset, probeKind, "DIRECT", null, null, null);
        Map<String, Object> observation = outcome.observation();
        if (!outcome.recorded()) {
            String code = observation.get("error_code") == null ? "probe_failed"
                    : String.valueOf(observation.get("error_code"));
            String message = observation.get("error") == null ? "探针无法执行" : String.valueOf(observation.get("error"));
            HttpStatus status = switch (code) {
                case "unknown_asset" -> HttpStatus.NOT_FOUND;
                case "ambiguous_asset", "service_not_configured" -> HttpStatus.BAD_REQUEST;
                case "rate_limited", "asset_busy", "probe_busy" -> HttpStatus.TOO_MANY_REQUESTS;
                case "cancelled" -> HttpStatus.SERVICE_UNAVAILABLE;
                default -> HttpStatus.INTERNAL_SERVER_ERROR;
            };
            throw new ApiException(status, code, message);
        }
        LinkedHashMap<String, Object> result = new LinkedHashMap<>(observation);
        String canonical = observation.get("asset") instanceof String value ? value : asset;
        if (assetRegistry.contains(canonical)) {
            result.put("display_name", assetRegistry.get(canonical).displayName());
        }
        Object converted = CapacityFormatter.publicUnits(result);
        if (converted instanceof Map<?, ?> map) {
            LinkedHashMap<String, Object> response = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                response.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return response;
        }
        throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", "服务器内部错误");
    }
}