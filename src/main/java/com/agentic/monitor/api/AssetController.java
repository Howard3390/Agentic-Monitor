package com.agentic.monitor.api;

import com.agentic.monitor.config.AppProperties;
import com.agentic.monitor.inventory.AssetConfig;
import com.agentic.monitor.inventory.AssetRegistry;
import com.agentic.monitor.inventory.InventoryException;
import com.agentic.monitor.model.ModelClient;
import com.agentic.monitor.observation.ObservationRepository;
import com.agentic.monitor.observation.StoredObservation;
import com.agentic.monitor.probe.ProbeKind;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 资产列表、最近观测与运行模式查询（均不触发任何采集）。 */
@RestController
@RequestMapping("/api")
public class AssetController {

    private final AssetRegistry assetRegistry;
    private final ObservationRepository observationRepository;
    private final AppProperties properties;
    private final ModelClient modelClient;

    public AssetController(AssetRegistry assetRegistry, ObservationRepository observationRepository,
                           AppProperties properties, ModelClient modelClient) {
        this.assetRegistry = assetRegistry;
        this.observationRepository = observationRepository;
        this.properties = properties;
        this.modelClient = modelClient;
    }

    @GetMapping("/assets")
    public Map<String, Object> assets() {
        return assetRegistry.publicList();
    }

    @GetMapping("/meta")
    public Map<String, Object> meta() {
        LinkedHashMap<String, Object> meta = new LinkedHashMap<>();
        meta.put("mode", properties.getMode());
        meta.put("demo", modelClient.demo());
        meta.put("model", modelClient.name());
        meta.put("assets", assetRegistry.all().size());
        meta.put("taskTimeoutSeconds", properties.getTaskTimeout().toSeconds());
        return meta;
    }

    @GetMapping("/assets/{asset}/observations")
    public Map<String, Object> observations(@PathVariable String asset,
                                            @RequestParam(name = "kind", required = false) String kind,
                                            @RequestParam(name = "limit", required = false) Integer limit) {
        String canonical;
        try {
            canonical = assetRegistry.resolve(asset);
        } catch (InventoryException ex) {
            HttpStatus status = "ambiguous_asset".equals(ex.getErrorCode())
                    ? HttpStatus.BAD_REQUEST : HttpStatus.NOT_FOUND;
            throw new ApiException(status, ex.getErrorCode(), ex.getMessage());
        }
        ProbeKind filterKind = null;
        if (kind != null && !kind.isBlank()) {
            filterKind = ProbeKind.fromObservationKind(kind.trim());
            if (filterKind == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_kind", "kind 只支持 snmp、docker、mysql");
            }
        }
        int effectiveLimit = ObservationRepository.PER_ASSET_LIMIT;
        if (limit != null) {
            if (limit < 1) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_limit", "limit 必须为正整数");
            }
            effectiveLimit = Math.min(limit, ObservationRepository.PER_ASSET_LIMIT);
        }
        List<StoredObservation> history = observationRepository.history(canonical);
        List<StoredObservation> filtered = new ArrayList<>();
        for (StoredObservation observation : history) {
            if (filterKind == null || filterKind.observationKind().equals(observation.kind())) {
                filtered.add(observation);
            }
        }
        int from = Math.max(0, filtered.size() - effectiveLimit);
        List<Map<String, Object>> result = new ArrayList<>();
        for (StoredObservation observation : filtered.subList(from, filtered.size())) {
            result.add(observation.toPublicMap());
        }
        AssetConfig config = assetRegistry.get(canonical);
        LinkedHashMap<String, Object> response = new LinkedHashMap<>();
        response.put("asset", canonical);
        response.put("display_name", config.displayName());
        response.put("observations", result);
        return response;
    }
}