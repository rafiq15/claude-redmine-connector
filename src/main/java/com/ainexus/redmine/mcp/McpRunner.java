package com.ainexus.redmine.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Wires the components together and serves MCP on stdio until stdin closes. */
@Component
public class McpRunner implements ApplicationRunner, ExitCodeGenerator {

    private static final Logger log = LoggerFactory.getLogger(McpRunner.class);

    private final String redmineUrl;
    private final String redmineApiKey;
    private final boolean writeEnabled;
    private int exitCode = 0;

    public McpRunner(@Value("${redmine.url:}") String redmineUrl,
                     @Value("${redmine.api-key:}") String redmineApiKey,
                     @Value("${redmine.write-enabled:false}") boolean writeEnabled) {
        this.redmineUrl = redmineUrl;
        this.redmineApiKey = redmineApiKey;
        this.writeEnabled = writeEnabled;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        // Keep a private handle on the real stdout, then point System.out at stderr
        // so stray prints can never corrupt the protocol stream.
        PrintStream protocolOut = new PrintStream(new FileOutputStream(FileDescriptor.out), false, StandardCharsets.UTF_8);
        System.setOut(System.err);

        RedmineConfig config;
        try {
            config = RedmineConfig.of(redmineUrl, redmineApiKey, writeEnabled);
        } catch (IllegalStateException e) {
            log.error("Configuration error: {}", e.getMessage());
            exitCode = 1;
            return;
        }

        ObjectMapper mapper = new ObjectMapper();
        RedmineTools tools = new RedmineTools(new RedmineClient(config, mapper), mapper, config.writeEnabled());
        log.info("Redmine MCP server starting ({}), Redmine URL: {}",
                config.writeEnabled() ? "WRITES ENABLED" : "read-only", config.baseUrl());
        new McpServer(mapper, tools, protocolOut).run();
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }
}
