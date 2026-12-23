package com.agentic.monitor;

import com.agentic.monitor.config.AppProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(AppProperties.class)
public class AgenticMonitorApplication {

    public static void main(String[] args) {
        SpringApplication.run(AgenticMonitorApplication.class, args);
    }
}