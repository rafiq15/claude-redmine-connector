package com.ainexus.redmine.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The Redmine tools: MCP definitions and implementations. Read tools are always available.
 * Write tools (create/update/comment/delete) are only listed and callable when write access
 * is enabled, and every write needs a two-step confirmation: the first call only returns a
 * preview and a one-time token, the write runs only when the same call is repeated with it.
 */
public class RedmineTools {

    private static final Logger log = LoggerFactory.getLogger(RedmineTools.class);

    private static final Pattern PROJECT_ID = Pattern.compile("[A-Za-z0-9_-]{1,100}");
    private static final Pattern STATUS = Pattern.compile("open|closed|\\*|\\d+");
    private static final Set<String> ISSUE_INCLUDES =
            Set.of("journals", "children", "attachments", "relations", "changesets", "watchers");
    private static final Set<String> WRITE_TOOLS =
            Set.of("create_issue", "update_issue", "add_issue_comment", "delete_issue");
    private static final int MAX_TEXT = 10_000;
    private static final int MAX_SUBJECT = 255;
    private static final long CONFIRMATION_TTL_SECONDS = 300;
    private static final int MAX_CUSTOM_FIELDS = 20;
    private static final BigDecimal MAX_HOURS = BigDecimal.valueOf(100_000);

    private final RedmineClient client;
    private final ObjectMapper mapper;
    private final boolean writeEnabled;
    private final Map<String, PendingWrite> pending = new ConcurrentHashMap<>();

    public RedmineTools(RedmineClient client, ObjectMapper mapper, boolean writeEnabled) {
        this.client = client;
        this.mapper = mapper;
        this.writeEnabled = writeEnabled;
    }

    /** A validated write, ready to preview or execute. */
    private record WriteAction(String tool, String summary, String method, String path, ObjectNode body, int issueId) {
        String key() {
            return method + " " + path + " " + (body == null ? "" : body);
        }
    }

    private record PendingWrite(String key, Instant expires) {}

    /** The "tools" array for tools/list. */
    public ArrayNode definitions() {
        ArrayNode tools = mapper.createArrayNode();

        tools.add(tool("get_projects", "List Redmine projects the API key can see.",
                schema(null,
                        prop("limit", "integer", "Max projects to return (1-100, default 25)."),
                        prop("offset", "integer", "Number of projects to skip (default 0)."))));

        tools.add(tool("get_project_by_id", "Get one Redmine project by numeric ID or string identifier.",
                schema(new String[] {"id"},
                        prop("id", "string", "Project numeric ID or identifier (e.g. 12 or 'my-project')."))));

        tools.add(tool("get_issues", "List Redmine issues, optionally filtered by project and status.",
                schema(null,
                        prop("project_id", "string", "Project numeric ID or identifier to filter by."),
                        prop("status", "string", "'open' (default), 'closed', '*' for all, or a numeric status ID."),
                        prop("limit", "integer", "Max issues to return (1-100, default 25)."),
                        prop("offset", "integer", "Number of issues to skip (default 0)."))));

        tools.add(tool("get_issue_by_id", "Get one Redmine issue by its numeric ID.",
                schema(new String[] {"id"},
                        prop("id", "integer", "Issue ID (positive integer)."),
                        prop("include", "string", "Optional comma-separated extras: journals (comments/history), "
                                + "children, attachments, relations, changesets, watchers."))));

        tools.add(tool("get_issue_statuses",
                "List issue statuses with their IDs (use the IDs for update_issue status_id or get_issues status).",
                schema(null)));

        tools.add(tool("get_trackers", "List trackers (Bug, Feature, ...) with their IDs.", schema(null)));

        tools.add(tool("get_priorities", "List issue priorities with their IDs (use for priority_id).",
                schema(null)));

        tools.add(tool("get_project_members",
                "List the members of a project with user IDs (use the user ID for assigned_to_id).",
                schema(new String[] {"project_id"},
                        prop("project_id", "string", "Project numeric ID or identifier."),
                        prop("limit", "integer", "Max members to return (1-100, default 25)."),
                        prop("offset", "integer", "Number of members to skip (default 0)."))));

        tools.add(tool("get_project_versions",
                "List a project's versions (milestones) with IDs and status (use the ID for fixed_version_id).",
                schema(new String[] {"project_id"},
                        prop("project_id", "string", "Project numeric ID or identifier."))));

        tools.add(tool("get_custom_fields",
                "List custom field definitions with IDs and names. Redmine only allows this for administrators; "
                        + "otherwise read an issue with get_issue_by_id and use the id/name pairs in its custom_fields.",
                schema(null)));

        if (writeEnabled) {
            String how = " REQUIRES USER CONFIRMATION: the first call changes nothing and returns a preview and a "
                    + "confirmation_token. Show the preview to the user and ask for an explicit yes. Only if they "
                    + "say yes, call again with identical arguments plus confirmation_token. If they say no or do "
                    + "not answer, do not call again.";

            tools.add(tool("create_issue", "CREATES a new Redmine issue." + how,
                    schema(new String[] {"project_id", "subject"},
                            prop("project_id", "string", "Project numeric ID or identifier."),
                            prop("subject", "string", "Issue subject (max 255 chars)."),
                            prop("description", "string", "Issue description."),
                            prop("tracker_id", "integer", "Tracker ID (see get_trackers)."),
                            prop("status_id", "integer", "Status ID (see get_issue_statuses)."),
                            prop("priority_id", "integer", "Priority ID (see get_priorities)."),
                            prop("assigned_to_id", "integer", "User ID to assign to (see get_project_members)."),
                            prop("start_date", "string", "Start date, YYYY-MM-DD."),
                            prop("due_date", "string", "Due date, YYYY-MM-DD."),
                            prop("done_ratio", "integer", "Percent done, 0-100."),
                            prop("parent_issue_id", "integer", "ID of the parent issue (e.g. the story) to link this "
                                    + "issue under."),
                            prop("fixed_version_id", "integer", "Target version ID (see get_project_versions)."),
                            prop("estimated_hours", "number", "Estimated time in hours, e.g. 6 or 1.5."),
                            customFieldsProp(),
                            confirmationProp())));

            tools.add(tool("update_issue",
                    "MODIFIES an existing issue's fields and/or adds a comment. Provide at least one field besides id."
                            + how,
                    schema(new String[] {"id"},
                            prop("id", "integer", "Issue ID to update."),
                            prop("status_id", "integer", "New status ID."),
                            prop("assigned_to_id", "integer", "User ID to assign to; 0 unassigns."),
                            prop("priority_id", "integer", "New priority ID."),
                            prop("tracker_id", "integer", "New tracker ID."),
                            prop("done_ratio", "integer", "Percent done, 0-100."),
                            prop("start_date", "string", "Start date, YYYY-MM-DD."),
                            prop("due_date", "string", "Due date, YYYY-MM-DD."),
                            prop("subject", "string", "New subject (max 255 chars)."),
                            prop("description", "string", "New description."),
                            prop("notes", "string", "Comment to add with this update."),
                            prop("parent_issue_id", "integer", "ID of the parent issue (e.g. the story) to link "
                                    + "under; 0 removes the parent."),
                            prop("fixed_version_id", "integer", "Target version ID (see get_project_versions); "
                                    + "0 clears it."),
                            prop("estimated_hours", "number", "Estimated time in hours, e.g. 6 or 1.5."),
                            customFieldsProp(),
                            confirmationProp())));

            tools.add(tool("add_issue_comment", "ADDS a comment (journal note) to an issue." + how,
                    schema(new String[] {"id", "notes"},
                            prop("id", "integer", "Issue ID to comment on."),
                            prop("notes", "string", "Comment text (max 10000 chars)."),
                            confirmationProp())));

            tools.add(tool("delete_issue",
                    "PERMANENTLY DELETES an issue (cannot be undone, children and time entries may go with it)." + how,
                    schema(new String[] {"id"},
                            prop("id", "integer", "Issue ID to delete."),
                            confirmationProp())));
        }
        return tools;
    }

    /** Runs a tool and returns the Redmine JSON response. */
    public JsonNode call(String name, JsonNode args) throws ToolException {
        if (WRITE_TOOLS.contains(name) && !writeEnabled) {
            throw new ToolException("Write operations are disabled on this server (read-only mode).");
        }
        return switch (name) {
            case "get_projects" -> client.get("/projects", paging(args));
            case "get_project_by_id" -> client.get("/projects/" + projectId(args, "id", true), Map.of());
            case "get_issues" -> getIssues(args);
            case "get_issue_by_id" -> getIssue(positiveInt(args, "id", true), include(args));
            case "get_issue_statuses" -> client.get("/issue_statuses", Map.of());
            case "get_trackers" -> client.get("/trackers", Map.of());
            case "get_priorities" -> client.get("/enumerations/issue_priorities", Map.of());
            case "get_project_members" -> {
                String project = projectId(args, "project_id", true);
                yield client.get("/projects/" + project + "/memberships", paging(args));
            }
            case "get_project_versions" ->
                    client.get("/projects/" + projectId(args, "project_id", true) + "/versions", Map.of());
            case "get_custom_fields" -> client.get("/custom_fields", Map.of());
            case "create_issue" -> confirmThenRun(args, buildCreate(args));
            case "update_issue" -> confirmThenRun(args, buildUpdate(args));
            case "add_issue_comment" -> confirmThenRun(args, buildComment(args));
            case "delete_issue" -> confirmThenRun(args, buildDelete(args));
            default -> throw new ToolException("Unknown tool: " + name);
        };
    }

    private JsonNode getIssues(JsonNode args) throws ToolException {
        Map<String, String> query = paging(args);
        String project = projectId(args, "project_id", false);
        if (project != null) {
            query.put("project_id", project);
        }
        String status = text(args, "status");
        if (status != null) {
            if (!STATUS.matcher(status).matches()) {
                throw new ToolException("'status' must be 'open', 'closed', '*' or a numeric status ID, got: " + status);
            }
            query.put("status_id", status);
        }
        return client.get("/issues", query);
    }

    private JsonNode getIssue(int id, String include) throws ToolException {
        Map<String, String> query = new LinkedHashMap<>();
        if (include != null) {
            query.put("include", include);
        }
        return client.get("/issues/" + id, query);
    }

    // ---- write actions: build (validate) ----

    private WriteAction buildCreate(JsonNode args) throws ToolException {
        String project = projectId(args, "project_id", true);
        ObjectNode issue = mapper.createObjectNode();
        issue.put("project_id", project);
        String subject = text(args, "subject");
        if (subject == null) {
            throw new ToolException("Missing required parameter 'subject'");
        }
        issueFields(args, issue, false);
        ObjectNode body = mapper.createObjectNode();
        body.set("issue", issue);
        return new WriteAction("create_issue", "Create a new issue in project " + project + ": \"" + subject + "\"",
                "POST", "/issues", body, 0);
    }

    private WriteAction buildUpdate(JsonNode args) throws ToolException {
        int id = positiveInt(args, "id", true);
        ObjectNode issue = mapper.createObjectNode();
        issueFields(args, issue, true);
        if (issue.isEmpty()) {
            throw new ToolException("Nothing to update: provide at least one of status_id, assigned_to_id, "
                    + "priority_id, tracker_id, done_ratio, start_date, due_date, subject, description, notes, "
                    + "parent_issue_id, fixed_version_id, estimated_hours, custom_fields");
        }
        ObjectNode body = mapper.createObjectNode();
        body.set("issue", issue);
        return new WriteAction("update_issue", "Update " + describeIssue(id), "PUT", "/issues/" + id, body, id);
    }

    private WriteAction buildComment(JsonNode args) throws ToolException {
        int id = positiveInt(args, "id", true);
        String notes = text(args, "notes");
        if (notes == null) {
            throw new ToolException("Missing required parameter 'notes'");
        }
        checkLength("notes", notes, MAX_TEXT);
        ObjectNode body = mapper.createObjectNode();
        body.putObject("issue").put("notes", notes);
        return new WriteAction("add_issue_comment", "Add a comment to " + describeIssue(id), "PUT", "/issues/" + id, body, id);
    }

    private WriteAction buildDelete(JsonNode args) throws ToolException {
        int id = positiveInt(args, "id", true);
        return new WriteAction("delete_issue", "PERMANENTLY DELETE " + describeIssue(id), "DELETE", "/issues/" + id, null, id);
    }

    /** Validates the optional issue fields shared by create and update. */
    private void issueFields(JsonNode args, ObjectNode issue, boolean allowNotes) throws ToolException {
        String subject = text(args, "subject");
        if (subject != null) {
            checkLength("subject", subject, MAX_SUBJECT);
            issue.put("subject", subject);
        }
        String description = text(args, "description");
        if (description != null) {
            checkLength("description", description, MAX_TEXT);
            issue.put("description", description);
        }
        putPositive(args, issue, "tracker_id");
        putPositive(args, issue, "status_id");
        putPositive(args, issue, "priority_id");

        Integer assignee = integer(args, "assigned_to_id");
        if (assignee != null) {
            if (assignee < 0) {
                throw new ToolException("'assigned_to_id' must be a user ID, or 0 to unassign");
            }
            issue.put("assigned_to_id", assignee == 0 ? "" : String.valueOf(assignee));
        }
        Integer done = integer(args, "done_ratio");
        if (done != null) {
            if (done < 0 || done > 100) {
                throw new ToolException("'done_ratio' must be between 0 and 100");
            }
            issue.put("done_ratio", done);
        }
        putDate(args, issue, "start_date");
        putDate(args, issue, "due_date");
        putLink(args, issue, "parent_issue_id");
        putLink(args, issue, "fixed_version_id");

        BigDecimal hours = decimal(args, "estimated_hours");
        if (hours != null) {
            if (hours.signum() < 0 || hours.compareTo(MAX_HOURS) > 0) {
                throw new ToolException("'estimated_hours' must be between 0 and " + MAX_HOURS);
            }
            issue.put("estimated_hours", hours);
        }
        ArrayNode customFields = customFields(args);
        if (customFields != null) {
            issue.set("custom_fields", customFields);
        }

        if (allowNotes) {
            String notes = text(args, "notes");
            if (notes != null) {
                checkLength("notes", notes, MAX_TEXT);
                issue.put("notes", notes);
            }
        }
    }

    // ---- confirmation gate ----

    /** First call: preview + token, nothing executed. Second call with a valid token: execute. */
    private JsonNode confirmThenRun(JsonNode args, WriteAction action) throws ToolException {
        String token = text(args, "confirmation_token");
        pending.values().removeIf(p -> p.expires().isBefore(Instant.now()));

        if (token == null) {
            String newToken = UUID.randomUUID().toString();
            pending.put(newToken, new PendingWrite(action.key(), Instant.now().plusSeconds(CONFIRMATION_TTL_SECONDS)));
            log.info("PREVIEW {} (awaiting confirmation)", action.tool());

            ObjectNode preview = mapper.createObjectNode();
            preview.put("status", "CONFIRMATION_REQUIRED");
            preview.put("executed", false);
            preview.put("action", action.summary());
            preview.put("request", action.method() + " " + action.path());
            if (action.body() != null) {
                preview.set("changes", action.body().path("issue"));
            }
            preview.put("confirmation_token", newToken);
            preview.put("expires_in_seconds", CONFIRMATION_TTL_SECONDS);
            preview.put("instructions", "NOTHING HAS BEEN CHANGED YET. Show this action to the user and ask them to "
                    + "confirm explicitly. If they say yes, call " + action.tool() + " again with exactly the same "
                    + "arguments plus this confirmation_token. If they say no or do not answer, do nothing.");
            return preview;
        }

        PendingWrite granted = pending.remove(token); // single use
        if (granted == null || granted.expires().isBefore(Instant.now())) {
            throw new ToolException("Confirmation token is invalid, expired or already used. Nothing was changed. "
                    + "Call " + action.tool() + " without confirmation_token to get a new preview.");
        }
        if (!granted.key().equals(action.key())) {
            throw new ToolException("The arguments differ from the previewed action, so the confirmation was rejected. "
                    + "Nothing was changed. Call " + action.tool() + " without confirmation_token to preview again.");
        }
        return execute(action);
    }

    private JsonNode execute(WriteAction action) throws ToolException {
        List<String> fields = new ArrayList<>();
        if (action.body() != null) {
            action.body().path("issue").fieldNames().forEachRemaining(fields::add);
        }
        log.info("WRITE {} {} {} fields={}", action.tool(), action.method(), action.path(), fields);

        return switch (action.method()) {
            case "POST" -> client.post(action.path(), action.body());
            case "PUT" -> {
                client.put(action.path(), action.body());
                yield getIssue(action.issueId(), action.body().path("issue").has("notes") ? "journals" : null);
            }
            case "DELETE" -> {
                client.delete(action.path());
                ObjectNode result = mapper.createObjectNode();
                result.put("deleted", true);
                result.put("issue_id", action.issueId());
                yield result;
            }
            default -> throw new ToolException("Unsupported method: " + action.method());
        };
    }

    /** Looks the issue up so the preview shows what will actually be touched. */
    private String describeIssue(int id) throws ToolException {
        JsonNode issue = client.get("/issues/" + id, Map.of()).path("issue");
        return "issue #" + id + " \"" + issue.path("subject").asText("?") + "\" (project "
                + issue.path("project").path("name").asText("?") + ", status "
                + issue.path("status").path("name").asText("?") + ")";
    }

    // ---- argument validation ----

    private String include(JsonNode args) throws ToolException {
        String value = text(args, "include");
        if (value == null) {
            return null;
        }
        for (String part : value.split(",")) {
            if (!ISSUE_INCLUDES.contains(part.trim())) {
                throw new ToolException("'include' values must be from " + ISSUE_INCLUDES + ", got: " + part.trim());
            }
        }
        return value.replace(" ", "");
    }

    private Map<String, String> paging(JsonNode args) throws ToolException {
        Map<String, String> query = new LinkedHashMap<>();
        Integer limit = integer(args, "limit");
        Integer offset = integer(args, "offset");
        if (limit != null && (limit < 1 || limit > 100)) {
            throw new ToolException("'limit' must be between 1 and 100");
        }
        if (offset != null && offset < 0) {
            throw new ToolException("'offset' must be 0 or greater");
        }
        query.put("limit", String.valueOf(limit == null ? 25 : limit));
        query.put("offset", String.valueOf(offset == null ? 0 : offset));
        return query;
    }

    private String projectId(JsonNode args, String field, boolean required) throws ToolException {
        String value = text(args, field);
        if (value == null) {
            if (required) {
                throw new ToolException("Missing required parameter '" + field + "'");
            }
            return null;
        }
        if (!PROJECT_ID.matcher(value).matches()) {
            throw new ToolException("'" + field + "' must be a project ID or identifier (letters, digits, '-', '_'), got: " + value);
        }
        return value;
    }

    private Integer positiveInt(JsonNode args, String field, boolean required) throws ToolException {
        Integer value = integer(args, field);
        if (value == null && required) {
            throw new ToolException("Missing required parameter '" + field + "'");
        }
        if (value != null && value < 1) {
            throw new ToolException("'" + field + "' must be a positive integer");
        }
        return value;
    }

    private void putPositive(JsonNode args, ObjectNode issue, String field) throws ToolException {
        Integer value = positiveInt(args, field, false);
        if (value != null) {
            issue.put(field, value);
        }
    }

    /** Reads a non-negative decimal such as 6 or 1.5; numeric strings are accepted. */
    private BigDecimal decimal(JsonNode args, String field) throws ToolException {
        JsonNode node = args.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.decimalValue();
        }
        if (node.isTextual() && node.asText().trim().matches("\\d{1,6}(\\.\\d{1,4})?")) {
            return new BigDecimal(node.asText().trim());
        }
        throw new ToolException("'" + field + "' must be a number of hours (e.g. 6 or 1.5), got: " + node.asText());
    }

    /** Validates custom_fields: an array of {id, value}; value may be text, a number, or a list. */
    private ArrayNode customFields(JsonNode args) throws ToolException {
        JsonNode node = args.get("custom_fields");
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isArray() || node.isEmpty() || node.size() > MAX_CUSTOM_FIELDS) {
            throw new ToolException("'custom_fields' must be an array of 1-" + MAX_CUSTOM_FIELDS
                    + " objects like {\"id\": 12, \"value\": \"1\"}");
        }
        ArrayNode out = mapper.createArrayNode();
        for (JsonNode entry : node) {
            Integer id = entry.isObject() ? integer(entry, "id") : null;
            if (id == null || id < 1) {
                throw new ToolException("Each custom field needs a positive integer 'id' "
                        + "(find IDs in get_issue_by_id's custom_fields or get_custom_fields)");
            }
            JsonNode value = entry.get("value");
            if (value == null) {
                throw new ToolException("Custom field " + id + " needs a 'value' (use \"\" to clear it)");
            }
            ObjectNode field = out.addObject();
            field.put("id", id);
            if (value.isArray()) {
                ArrayNode values = field.putArray("value");
                for (JsonNode item : value) {
                    values.add(customValue(id, item));
                }
            } else {
                field.put("value", customValue(id, value));
            }
        }
        return out;
    }

    private String customValue(int id, JsonNode value) throws ToolException {
        if (value.isNull()) {
            return "";
        }
        if (!value.isValueNode()) {
            throw new ToolException("Custom field " + id + " has an unsupported value; use text, a number or a list of texts");
        }
        String text = value.asText();
        checkLength("custom field " + id + " value", text, MAX_TEXT);
        return text;
    }

    /** An ID that links the issue to another record; 0 clears the link (Redmine takes ""). */
    private void putLink(JsonNode args, ObjectNode issue, String field) throws ToolException {
        Integer value = integer(args, field);
        if (value != null) {
            if (value < 0) {
                throw new ToolException("'" + field + "' must be a positive ID, or 0 to clear it");
            }
            issue.put(field, value == 0 ? "" : String.valueOf(value));
        }
    }

    private void putDate(JsonNode args, ObjectNode issue, String field) throws ToolException {
        String value = text(args, field);
        if (value != null) {
            try {
                issue.put(field, LocalDate.parse(value).toString());
            } catch (DateTimeParseException e) {
                throw new ToolException("'" + field + "' must be a valid date in YYYY-MM-DD format, got: " + value);
            }
        }
    }

    private void checkLength(String field, String value, int max) throws ToolException {
        if (value.length() > max) {
            throw new ToolException("'" + field + "' must be at most " + max + " characters");
        }
    }

    /** Reads a text-ish argument; numbers are accepted and converted. */
    private String text(JsonNode args, String field) throws ToolException {
        JsonNode node = args.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual() && !node.isIntegralNumber()) {
            throw new ToolException("'" + field + "' must be a string");
        }
        String value = node.asText().trim();
        return value.isEmpty() ? null : value;
    }

    /** Reads an integer argument; numeric strings are accepted. */
    private Integer integer(JsonNode args, String field) throws ToolException {
        JsonNode node = args.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isIntegralNumber() && node.canConvertToInt()) {
            return node.asInt();
        }
        if (node.isTextual() && node.asText().trim().matches("-?\\d{1,9}")) {
            return Integer.parseInt(node.asText().trim());
        }
        throw new ToolException("'" + field + "' must be an integer");
    }

    // ---- schema helpers ----

    private record Prop(String name, ObjectNode schema) {}

    private Prop prop(String name, String type, String description) {
        ObjectNode schema = mapper.createObjectNode();
        schema.put("type", type);
        schema.put("description", description);
        return new Prop(name, schema);
    }

    private Prop customFieldsProp() {
        ObjectNode schema = mapper.createObjectNode();
        schema.put("type", "array");
        schema.put("description", "Custom field values, e.g. [{\"id\": 12, \"value\": \"1\"}]. Find a field's ID in "
                + "get_issue_by_id's custom_fields (matched by name) or get_custom_fields. Use \"\" to clear a value.");
        ObjectNode item = schema.putObject("items");
        item.put("type", "object");
        ObjectNode itemProps = item.putObject("properties");
        itemProps.putObject("id").put("type", "integer");
        itemProps.putObject("value").put("description", "Text, number, or list of texts for multi-value fields.");
        item.putArray("required").add("id").add("value");
        return new Prop("custom_fields", schema);
    }

    private Prop confirmationProp() {
        return prop("confirmation_token", "string",
                "Omit on the first call. Pass the token from the preview ONLY after the user explicitly confirmed.");
    }

    private ObjectNode schema(String[] required, Prop... props) {
        ObjectNode schema = mapper.createObjectNode();
        schema.put("type", "object");
        ObjectNode properties = schema.putObject("properties");
        for (Prop p : props) {
            properties.set(p.name(), p.schema());
        }
        ArrayNode req = schema.putArray("required");
        if (required != null) {
            for (String r : required) {
                req.add(r);
            }
        }
        return schema;
    }

    private ObjectNode tool(String name, String description, ObjectNode inputSchema) {
        ObjectNode tool = mapper.createObjectNode();
        tool.put("name", name);
        tool.put("description", description);
        tool.set("inputSchema", inputSchema);
        return tool;
    }
}
