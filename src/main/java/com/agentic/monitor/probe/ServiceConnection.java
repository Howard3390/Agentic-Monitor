package com.agentic.monitor.probe;

import com.agentic.monitor.inventory.AssetConfig;
import com.agentic.monitor.inventory.ServiceSettings;

import java.util.ArrayList;
import java.util.List;

/**
 * 解析服务连接参数：host/port/user/password 全部来自环境变量，
 * 连接前必须确认解析出的 host 与资产清单一致。
 */
public record ServiceConnection(String host, int port, String user, String password) {

    public static ServiceConnection resolve(String asset, AssetConfig config, String service, EnvProvider env) {
        ServiceSettings settings = config.service(service);
        if (settings == null) {
            throw new ProbeConfigException("service_not_configured", service + " is not configured for this asset");
        }
        List<String> names = List.of(settings.hostEnv(), settings.portEnv(), settings.userEnv(), settings.passwordEnv());
        List<String> values = new ArrayList<>(names.size());
        for (String name : names) {
            values.add(env.get(name));
        }
        List<String> missing = new ArrayList<>();
        for (int index = 0; index < names.size(); index++) {
            String value = values.get(index);
            if (value == null || value.isBlank()) {
                missing.add(names.get(index));
            }
        }
        if (!missing.isEmpty()) {
            throw new ProbeConfigException("missing_env", "Missing environment variable(s): " + String.join(", ", missing));
        }
        String host = values.get(0);
        String portText = values.get(1);
        String user = values.get(2);
        String password = values.get(3);
        if (!host.equals(config.host())) {
            throw new ProbeConfigException("host_mismatch", names.get(0) + " must match this asset's inventory host");
        }
        int port;
        try {
            port = Integer.parseInt(portText.trim());
        } catch (NumberFormatException ex) {
            throw new ProbeConfigException("invalid_port", names.get(1) + " must be a TCP port");
        }
        if (port < 1 || port > 65535) {
            throw new ProbeConfigException("invalid_port", names.get(1) + " must be a TCP port");
        }
        return new ServiceConnection(host, port, user, password);
    }
}