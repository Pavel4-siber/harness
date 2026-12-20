package org.example.mcpserver;

import org.example.mcpserver.tools.LearningTools;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class McpServerConfig {

    @Bean
    ToolCallbackProvider learningToolsProvider(LearningTools tools) {
        return ToolCallbackProvider.from(ToolCallbacks.from(tools));
    }
}
