package com.example.faas;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@ConfigurationPropertiesScan
public class FaasApplication {

	public static void main(String[] args) {
		if (args.length > 0 && args[0].equals("keys")) {
			System.exit(KeyCommand.run(args));
		}
		SpringApplication.run(FaasApplication.class, args);
	}

}