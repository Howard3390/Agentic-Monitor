package com.agentic.monitor.probe;

/** 环境变量读取抽象：live 从 Spring Environment（含 .env 与系统环境变量）解析，测试可注入固定值。 */
@FunctionalInterface
public interface EnvProvider {

    String get(String name);
}