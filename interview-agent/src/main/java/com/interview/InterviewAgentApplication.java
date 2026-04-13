package com.interview;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.retry.annotation.EnableRetry;

@EnableRetry
@SpringBootApplication
public class InterviewAgentApplication {
    public static void main(String[] args) {
        SpringApplication.run(InterviewAgentApplication.class, args);
    }
}
