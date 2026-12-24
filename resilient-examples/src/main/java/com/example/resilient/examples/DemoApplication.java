package com.example.resilient.examples;

import java.io.IOException;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class DemoApplication {
	public static void main(String[] args) {
		SpringApplication.run(DemoApplication.class, args);
	}

	@Bean(destroyMethod = "close")
	DemoUpstream demoUpstream() throws IOException {
		return new DemoUpstream();
	}
}
