package com.agentic.monitor.inventory;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;

/** 已校验的资产清单；只允许查询清单内的资产名或唯一匹配的 IP。 */
public final class AssetRegistry {

    private final Map<String, AssetConfig> assets;

    public AssetRegistry(Map<String, AssetConfig> assets) {
        this.assets = Collections.unmodifiableMap(new LinkedHashMap<>(assets));
    }

    public Collection<AssetConfig> all() {
        return assets.values();
    }

    public AssetConfig get(String name) {
        return assets.get(name);
    }

    public boolean contains(String name) {
        return assets.containsKey(name);
    }

    /**
     * 允许按清单名称或清单内唯一 IP 选择资产；禁止任意目标。
     *
     * @throws InventoryException unknown_asset / ambiguous_asset
     */
    public String resolve(String reference) {
        if (reference == null || reference.isBlank()) {
            throw new InventoryException("unknown_asset", "Asset is not in the inventory");
        }
        if (assets.containsKey(reference)) {
            return reference;
        }
        LinkedHashSet<String> matches = new LinkedHashSet<>();
        for (AssetConfig asset : assets.values()) {
            if (reference.equals(asset.host())) {
                matches.add(asset.name());
            }
        }
        if (matches.size() == 1) {
            return matches.iterator().next();
        }
        if (matches.size() > 1) {
            throw new InventoryException("ambiguous_asset",
                    "IP " + reference + " 对应多个资产，请使用资产名");
        }
        throw new InventoryException("unknown_asset", "Asset is not in the inventory");
    }

    /** 脱敏的资产列表：仅包含公开字段，不暴露环境变量名。 */
    public Map<String, Object> publicAsset(AssetConfig asset) {
        LinkedHashMap<String, Object> item = new LinkedHashMap<>();
        item.put("name", asset.name());
        item.put("display_name", asset.displayName());
        item.put("kind", asset.kind());
        item.put("host", asset.host());
        item.put("description", asset.description());
        item.put("services", asset.serviceNames());
        return item;
    }

    public Map<String, Object> publicList() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("assets", assets.values().stream().map(this::publicAsset).toList());
        return result;
    }
}