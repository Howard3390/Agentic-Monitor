package com.agentic.monitor.probe;

import org.snmp4j.CommunityTarget;
import org.snmp4j.PDU;
import org.snmp4j.Snmp;
import org.snmp4j.TransportMapping;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.smi.Null;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.UdpAddress;
import org.snmp4j.smi.Variable;
import org.snmp4j.smi.VariableBinding;
import org.snmp4j.transport.DefaultUdpTransportMapping;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 基于 SNMP4J 的 SNMPv2c 只读会话：单次请求超时 2 秒、重试 1 次。 */
public class Snmp4jSession implements SnmpSession {

    public static final long TIMEOUT_MILLIS = 2000L;
    public static final int RETRIES = 1;

    private final Snmp snmp;
    private final CommunityTarget<UdpAddress> target;

    public Snmp4jSession(String host, int port, String community) {
        try {
            TransportMapping<UdpAddress> transport = new DefaultUdpTransportMapping();
            this.snmp = new Snmp(transport);
            transport.listen();
            CommunityTarget<UdpAddress> communityTarget = new CommunityTarget<>();
            communityTarget.setCommunity(new OctetString(community));
            communityTarget.setAddress(new UdpAddress(InetAddress.getByName(host), port));
            communityTarget.setVersion(org.snmp4j.mp.SnmpConstants.version2c);
            communityTarget.setTimeout(TIMEOUT_MILLIS);
            communityTarget.setRetries(RETRIES);
            this.target = communityTarget;
        } catch (IOException | RuntimeException ex) {
            throw new SnmpException("snmp_error", "SNMP session could not be opened");
        }
    }

    @Override
    public Map<String, String> get(List<String> oids) {
        if (oids.isEmpty()) {
            return Map.of();
        }
        PDU request = new PDU();
        request.setType(PDU.GET);
        for (String oid : oids) {
            request.add(new VariableBinding(new OID(oid)));
        }
        PDU response = send(request);
        List<? extends VariableBinding> bindings = response.getVariableBindings();
        if (bindings.size() != oids.size()) {
            throw new SnmpException("snmp_error", "SNMP response is incomplete");
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (int index = 0; index < oids.size(); index++) {
            values.put(oids.get(index), valueOf(bindings.get(index), 400));
        }
        return values;
    }

    @Override
    public Map<Integer, String> walk(String prefix, int limit) {
        if (limit <= 0) {
            return Map.of();
        }
        Map<Integer, String> rows = new LinkedHashMap<>();
        OID current = new OID(prefix);
        String prefixDot = prefix + ".";
        int guard = 0;
        while (rows.size() < limit && guard++ < limit + 8) {
            PDU request = new PDU();
            request.setType(PDU.GETNEXT);
            request.add(new VariableBinding(current));
            PDU response = send(request);
            List<? extends VariableBinding> bindings = response.getVariableBindings();
            if (bindings.isEmpty()) {
                break;
            }
            VariableBinding binding = bindings.get(0);
            Variable variable = binding.getVariable();
            if (variable == null || variable instanceof Null) {
                break;
            }
            OID next = binding.getOid();
            if (next == null) {
                break;
            }
            String oidText = next.toString();
            if (!oidText.startsWith(prefixDot)) {
                break;
            }
            if (next.compareTo(current) <= 0) {
                break;
            }
            String suffix = oidText.substring(prefixDot.length());
            if (suffix.matches("\\d+")) {
                try {
                    rows.put(Integer.parseInt(suffix), truncate(variable.toString(), 200));
                } catch (NumberFormatException ignored) {
                    // 后缀超出 int 范围，跳过
                }
            }
            current = next;
        }
        return rows;
    }

    private PDU send(PDU request) {
        ResponseEvent<UdpAddress> event;
        try {
            event = snmp.send(request, target);
        } catch (IOException ex) {
            throw new SnmpException("snmp_error", "SNMP request failed");
        }
        if (event == null) {
            throw new SnmpException("snmp_error", "SNMP request failed");
        }
        if (event.getError() != null) {
            throw new SnmpException("snmp_error", "SNMP request failed");
        }
        PDU response = event.getResponse();
        if (response == null) {
            throw new SnmpException("snmp_timeout", "SNMP request timed out");
        }
        if (response.getErrorStatus() != 0) {
            String status = response.getErrorStatusText();
            throw new SnmpException("snmp_error", "SNMP " + (status == null ? "error" : status)
                    + " at index " + response.getErrorIndex());
        }
        return response;
    }

    private static String valueOf(VariableBinding binding, int maxLength) {
        Variable variable = binding.getVariable();
        if (variable == null || variable instanceof Null) {
            return null;
        }
        return truncate(variable.toString(), maxLength);
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    public static List<String> oids(String... values) {
        List<String> list = new ArrayList<>(values.length);
        for (String value : values) {
            list.add(value);
        }
        return list;
    }

    @Override
    public void close() {
        try {
            snmp.close();
        } catch (IOException ignored) {
            // 忽略关闭异常
        }
    }
}