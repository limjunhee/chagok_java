package com.example.chagok;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

@SpringBootApplication
@EnableJpaAuditing 
public class ChagokApplication {

	public static void main(String[] args) {
		SpringApplication.run(ChagokApplication.class, args);
	}
}
