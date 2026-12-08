package com.ainexus.redmine.mcp;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class RedmineMcpApplication {

    public static void main(String[] args) {
        System.exit(SpringApplication.exit(SpringApplication.run(RedmineMcpApplication.class, args)));
    }
}
