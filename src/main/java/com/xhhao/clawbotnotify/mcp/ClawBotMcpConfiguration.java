package com.xhhao.clawbotnotify.mcp;

import com.xhhao.clawbotnotify.assistant.runtime.AssistantRuntimeService;
import com.xhhao.clawbotnotify.binding.BindingService;
import com.xhhao.clawbotnotify.command.CommandRecordService;
import com.xhhao.clawbotnotify.cs.CsConsoleService;
import com.xhhao.clawbotnotify.delivery.TestDeliveryService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** MCP API 由 mcp-server 插件类加载器提供，Provider 不参与组件扫描。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "run.halo.mcpserver.api.McpToolProvider")
public class ClawBotMcpConfiguration {
    @Bean
    McpToolSupport clawBotMcpToolSupport() {
        return new McpToolSupport();
    }

    @Bean
    ClawBotMcpToolProvider clawBotMcpToolProvider(McpToolSupport support, BindingService bindings,
                                                  TestDeliveryService deliveries, CommandRecordService commands,
                                                  CsConsoleService sessions, AssistantRuntimeService runtime) {
        return new ClawBotMcpToolProvider(support, bindings, deliveries, commands, sessions, runtime);
    }
}
