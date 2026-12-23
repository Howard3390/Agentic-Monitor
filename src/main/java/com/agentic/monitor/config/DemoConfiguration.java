package com.agentic.monitor.config;

import com.agentic.monitor.demo.DemoDockerProbe;
import com.agentic.monitor.demo.DemoMySqlProbe;
import com.agentic.monitor.demo.DemoSnmpProbe;
import com.agentic.monitor.model.DemoModelClient;
import com.agentic.monitor.model.ModelClient;
import com.agentic.monitor.model.ScriptedDemoModel;
import com.agentic.monitor.probe.DockerProbe;
import com.agentic.monitor.probe.MySqlProbe;
import com.agentic.monitor.probe.SnmpProbe;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** demo 模式：脚本化假模型 + 固定夹具探针，不连接外网、真实主机或模型，也不读取真实凭据。 */
@Configuration
@Profile("demo")
public class DemoConfiguration {

    @Bean
    public ModelClient modelClient(AppProperties properties) {
        return new DemoModelClient(new ScriptedDemoModel(properties.getDemo().getModelDelayMs()));
    }

    @Bean
    public SnmpProbe snmpProbe(AppProperties properties) {
        return new DemoSnmpProbe(properties.getDemo());
    }

    @Bean
    public DockerProbe dockerProbe(AppProperties properties) {
        return new DemoDockerProbe(properties.getDemo());
    }

    @Bean
    public MySqlProbe mySqlProbe(AppProperties properties) {
        return new DemoMySqlProbe(properties.getDemo());
    }
}