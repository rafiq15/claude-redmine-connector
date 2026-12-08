package com.ainexus.redmine.mcp;

/** A failure to report back to the MCP client as a tool error (isError=true). */
public class ToolException extends Exception {

    public ToolException(String message) {
        super(message);
    }
}
