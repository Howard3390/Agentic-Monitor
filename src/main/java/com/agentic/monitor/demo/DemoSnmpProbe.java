package com.agentic.monitor.demo;

import com.agentic.monitor.config.AppProperties;
import com.agentic.monitor.inventory.AssetConfig;
import com.agentic.monitor.probe.LinuxHostReader;
import com.agentic.monitor.probe.ProbeInterruptedException;
import com.agentic.monitor.probe.SnmpProbe;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * demo SNMP 探针：使用固定夹具 OID 驱动真实的 LinuxHostReader 计算，
 * 不连接任何真实设备；example-slow 注入慢速延迟用于演示取消与超时。
 */
public class DemoSnmpProbe implements SnmpProbe {

    private final AppProperties.Demo demo;
    private final LinuxHostReader reader;

    public DemoSnmpProbe(AppProperties.Demo demo) {
        this.demo = demo;
        this.reader = new LinuxHostReader(demo.getSnmpSampleWindowMs(), LinuxHostReader.TimeSource.SYSTEM);
    }

    @Override
    public Map<String, Object> probe(String asset, AssetConfig config) {
        boolean slow = DemoFixtures.ASSET_SLOW.equals(asset);
        sleep(slow ? demo.getSlowProbeDelayMs() : demo.getProbeDelayMs());
        FixtureSnmpSession session = DemoFixtures.snmpSession(asset);
        Map<String, Object> inspection = reader.inspect(config.host(), config.port(), session, "demo");
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("asset", asset);
        result.put("kind", "snmp_v2c");
        result.putAll(inspection);
        result.put("kind", "snmp_v2c");
        return result;
    }

    static void sleep(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ProbeInterruptedException();
        }
    }
}