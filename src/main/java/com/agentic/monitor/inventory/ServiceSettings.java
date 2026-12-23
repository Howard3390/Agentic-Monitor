package com.agentic.monitor.inventory;

/** 服务连接配置只保存环境变量名；真实值只在探针内部从环境解析。 */
public record ServiceSettings(String hostEnv, String portEnv, String userEnv, String passwordEnv) {
}