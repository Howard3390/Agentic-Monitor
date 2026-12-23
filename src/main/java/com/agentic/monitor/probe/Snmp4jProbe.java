package com.agentic.monitor.probe;

import com.agentic.monitor.inventory.AssetConfig;
import com.agentic.monitor.util.Sanitizer;
import com.agentic.monitor.util.Times;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * live 模式 SNMP 探针：community 只在探针内部从环境解析；
 * linux_host 使用 LinuxHostReader 固定 OID，普通模式只查询清单定义的 1–20 个 OID。
 */
public class Snmp4jProbe implements SnmpProbe {

    private final EnvProvider env;
    private final LinuxHostReader linuxHostReader;
    private final SnmpSessionFactory sessionFactory;

    public Snmp4jProbe(EnvProvider env) {
        this(env, new LinuxHostReader(), Snmp4jSession::new);
    }

    public Snmp4jProbe(EnvProvider env, LinuxHostReader linuxHostReader, SnmpSessionFactory sessionFactory) {
        this.env = env;
        this.linuxHostReader = linuxHostReader;
        this.sessionFactory = sessionFactory;
    }

    @Override
    public Map<String, Object> probe(String asset, AssetConfig config) {
        LinkedHashMap<String, Object> base = new LinkedHashMap<>();
        base.put("asset", asset);
        base.put("kind", "snmp_v2c");
        base.put("checked_at", Times.nowIso());
        String community = env.get(config.communityEnv());
        if (community == null || community.isBlank()) {
            base.put("ok", false);
            base.put("error_code", "missing_env");
            base.put("error", "Environment variable " + config.communityEnv() + " is not set");
            return base;
        }
        if (config.isLinuxHostProfile()) {
            Map<String, Object> result;
            try (SnmpSession session = sessionFactory.open(config.host(), config.port(), community)) {
                result = linuxHostReader.inspect(config.host(), config.port(), session, community);
            } catch (SnmpException ex) {
                result = new LinkedHashMap<>();
                result.put("ok", false);
                result.put("error", Sanitizer.redact(ex.getMessage(), community));
                result.put("error_code", ex.getErrorCode());
            }
            result.put("asset", asset);
            result.put("kind", "snmp_v2c");
            if (result.get("ok") == null) {
                result.put("ok", false);
            }
            return result;
        }
        return probePlain(asset, config, community, base);
    }

    private Map<String, Object> probePlain(String asset, AssetConfig config, String community,
                                           LinkedHashMap<String, Object> base) {
        Map<String, String> checks = config.checks();
        List<String> oids = new ArrayList<>(checks.values());
        try (SnmpSession session = sessionFactory.open(config.host(), config.port(), community)) {
            Map<String, String> raw = session.get(oids);
            LinkedHashMap<String, Object> values = new LinkedHashMap<>();
            List<String> unsupported = new ArrayList<>();
            int index = 0;
            for (Map.Entry<String, String> check : checks.entrySet()) {
                String value = raw.get(check.getValue());
                if (value == null) {
                    unsupported.add(check.getKey());
                }
                LinkedHashMap<String, Object> item = new LinkedHashMap<>();
                item.put("oid", check.getValue());
                item.put("value", value);
                values.put(check.getKey(), item);
                index++;
            }
            boolean ok = unsupported.isEmpty();
            base.put("ok", ok);
            base.put("values", values);
            if (!unsupported.isEmpty()) {
                base.put("error", "Unsupported OIDs: " + String.join(", ", unsupported));
                base.put("error_code", "unsupported_oids");
            }
        } catch (SnmpException ex) {
            base.put("ok", false);
            base.put("error", Sanitizer.redact(ex.getMessage(), community));
            base.put("error_code", ex.getErrorCode());
        } catch (RuntimeException ex) {
            base.put("ok", false);
            base.put("error", "snmp check failed: " + Sanitizer.exceptionType(ex));
            base.put("error_code", "snmp_error");
        }
        return base;
    }
}