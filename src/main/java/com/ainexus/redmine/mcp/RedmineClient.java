package com.ainexus.redmine.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/**
 * Minimal Redmine REST client. GET is always available; PUT, POST and DELETE are refused
 * unless writes are enabled in the configuration.
 */
public class RedmineClient {

    private final RedmineConfig config;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER) // never forward the API key to another host
            .build();

    public RedmineClient(RedmineConfig config, ObjectMapper mapper) {
        this.config = config;
        this.mapper = mapper;
    }

    /** GET {baseUrl}{path}.json with the given query parameters. */
    public JsonNode get(String path, Map<String, String> query) throws ToolException {
        StringJoiner qs = new StringJoiner("&");
        query.forEach((k, v) -> qs.add(enc(k) + "=" + enc(v)));
        String url = config.baseUrl() + path + ".json" + (query.isEmpty() ? "" : "?" + qs);
        return send(request(url).GET().build(), path);
    }

    /** PUT {baseUrl}{path}.json with a JSON body. Fails unless write access is enabled. */
    public JsonNode put(String path, JsonNode body) throws ToolException {
        requireWrites();
        return send(request(config.baseUrl() + path + ".json")
                .header("Content-Type", "application/json")
                .PUT(jsonBody(body))
                .build(), path);
    }

    /** POST {baseUrl}{path}.json with a JSON body. Fails unless write access is enabled. */
    public JsonNode post(String path, JsonNode body) throws ToolException {
        requireWrites();
        return send(request(config.baseUrl() + path + ".json")
                .header("Content-Type", "application/json")
                .POST(jsonBody(body))
                .build(), path);
    }

    /** DELETE {baseUrl}{path}.json. Fails unless write access is enabled. */
    public JsonNode delete(String path) throws ToolException {
        requireWrites();
        return send(request(config.baseUrl() + path + ".json").DELETE().build(), path);
    }

    private void requireWrites() throws ToolException {
        if (!config.writeEnabled()) {
            throw new ToolException("Write operations are disabled. Set redmine.write-enabled=true "
                    + "(or REDMINE_WRITE_ENABLED=true) and restart the server to allow edits.");
        }
    }

    private static HttpRequest.BodyPublisher jsonBody(JsonNode body) {
        return HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8);
    }

    private HttpRequest.Builder request(String url) {
        return HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("X-Redmine-API-Key", config.apiKey())
                .header("Accept", "application/json");
    }

    private JsonNode send(HttpRequest request, String path) throws ToolException {
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolException("Request to Redmine was interrupted");
        } catch (IOException e) {
            throw new ToolException("Cannot reach Redmine at " + config.baseUrl()
                    + " (" + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()) + ")");
        }

        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            String body = response.body();
            if (body == null || body.isBlank()) { // e.g. 204 No Content after a PUT
                return mapper.createObjectNode();
            }
            try {
                return mapper.readTree(body);
            } catch (IOException e) {
                throw new ToolException("Redmine returned a response that is not valid JSON");
            }
        }
        throw new ToolException(switch (status) {
            case 401 -> "Redmine rejected the API key (HTTP 401). Check REDMINE_API_KEY and that the REST API is enabled.";
            case 403 -> "Access denied by Redmine (HTTP 403). The API key's user lacks permission for this action.";
            case 404 -> "Not found in Redmine (HTTP 404): " + path;
            case 422 -> "Redmine rejected the request (HTTP 422): " + validationErrors(response.body());
            default -> "Redmine returned HTTP " + status + " for " + path;
        });
    }

    /** Extracts {"errors":[...]} messages from a 422 body, falling back to the raw body. */
    private String validationErrors(String body) {
        try {
            JsonNode errors = mapper.readTree(body).path("errors");
            if (errors.isArray() && !errors.isEmpty()) {
                List<String> messages = new ArrayList<>();
                errors.forEach(e -> messages.add(e.asText()));
                return String.join("; ", messages);
            }
        } catch (IOException | RuntimeException ignored) {
            // fall through to raw body
        }
        return body == null ? "" : body;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
