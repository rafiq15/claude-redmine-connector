package com.ainexus.redmine.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** JSON-RPC 2.0 / MCP (2024-11-05) server over stdio: one JSON message per line. */
public class McpServer {

    private static final Logger log = LoggerFactory.getLogger(McpServer.class);

    static final String PROTOCOL_VERSION = "2024-11-05";

    private static final int PARSE_ERROR = -32700;
    private static final int INVALID_REQUEST = -32600;
    private static final int METHOD_NOT_FOUND = -32601;
    private static final int INVALID_PARAMS = -32602;
    private static final int INTERNAL_ERROR = -32603;

    private final ObjectMapper mapper;
    private final RedmineTools tools;
    private final PrintStream out;

    public McpServer(ObjectMapper mapper, RedmineTools tools, PrintStream protocolOut) {
        this.mapper = mapper;
        this.tools = tools;
        this.out = protocolOut;
    }

    /** Reads requests from stdin until EOF. */
    public void run() throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null) {
            if (!line.isBlank()) {
                handleLine(line);
            }
        }
        log.info("stdin closed, shutting down");
    }

    private void handleLine(String line) {
        JsonNode request;
        try {
            request = mapper.readTree(line.startsWith("﻿") ? line.substring(1) : line);
        } catch (JsonProcessingException e) {
            sendError(null, PARSE_ERROR, "Parse error: invalid JSON");
            return;
        }
        if (request == null || !request.isObject() || !request.path("method").isTextual()) {
            sendError(null, INVALID_REQUEST, "Invalid request: expected a JSON-RPC object with a 'method'");
            return;
        }

        JsonNode id = request.get("id");
        String method = request.get("method").asText();
        boolean isNotification = id == null || id.isNull();
        JsonNode params = request.path("params");

        try {
            switch (method) {
                case "initialize" -> {
                    if (!isNotification) {
                        sendResult(id, initializeResult());
                    }
                }
                case "ping" -> {
                    if (!isNotification) {
                        sendResult(id, mapper.createObjectNode());
                    }
                }
                case "tools/list" -> {
                    if (!isNotification) {
                        ObjectNode result = mapper.createObjectNode();
                        result.set("tools", tools.definitions());
                        sendResult(id, result);
                    }
                }
                case "tools/call" -> {
                    if (!isNotification) {
                        handleToolCall(id, params);
                    }
                }
                default -> {
                    // Notifications (e.g. notifications/initialized) need no reply.
                    if (!isNotification) {
                        sendError(id, METHOD_NOT_FOUND, "Method not found: " + method);
                    }
                }
            }
        } catch (RuntimeException e) {
            log.error("Unhandled error processing '{}'", method, e);
            if (!isNotification) {
                sendError(id, INTERNAL_ERROR, "Internal error");
            }
        }
    }

    private ObjectNode initializeResult() {
        ObjectNode result = mapper.createObjectNode();
        result.put("protocolVersion", PROTOCOL_VERSION);
        result.putObject("capabilities").putObject("tools");
        ObjectNode info = result.putObject("serverInfo");
        info.put("name", "redmine-mcp-server");
        info.put("version", "1.0.0");
        return result;
    }

    private void handleToolCall(JsonNode id, JsonNode params) {
        String name = params.path("name").asText(null);
        if (name == null || name.isBlank()) {
            sendError(id, INVALID_PARAMS, "Missing tool 'name'");
            return;
        }
        JsonNode args = params.path("arguments");
        if (args.isMissingNode() || args.isNull()) {
            args = mapper.createObjectNode();
        } else if (!args.isObject()) {
            sendError(id, INVALID_PARAMS, "'arguments' must be an object");
            return;
        }

        ObjectNode result = mapper.createObjectNode();
        try {
            JsonNode data = tools.call(name, args);
            result.put("isError", false);
            result.putArray("content").addObject().put("type", "text").put("text", data.toString());
        } catch (ToolException e) {
            log.warn("Tool '{}' failed: {}", name, e.getMessage());
            result.put("isError", true);
            result.putArray("content").addObject().put("type", "text").put("text", e.getMessage());
        }
        sendResult(id, result);
    }

    private void sendResult(JsonNode id, JsonNode result) {
        ObjectNode response = mapper.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", id);
        response.set("result", result);
        write(response);
    }

    private void sendError(JsonNode id, int code, String message) {
        ObjectNode response = mapper.createObjectNode();
        response.put("jsonrpc", "2.0");
        if (id == null) {
            response.putNull("id");
        } else {
            response.set("id", id);
        }
        ObjectNode error = response.putObject("error");
        error.put("code", code);
        error.put("message", message);
        write(response);
    }

    private void write(JsonNode message) {
        // Jackson's compact output never contains raw newlines, so one line = one message.
        out.println(message.toString());
        out.flush();
    }
}
