package com.example.faas;

import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/** {@code java -jar app.jar keys add <name>} or {@code keys revoke <name>}, for whoever runs the service. */
final class KeyCommand {

    private KeyCommand() {
    }

    static int run(String[] args) {
        if (args.length != 3 || !args[1].matches("add|revoke")) {
            System.err.println("Usage: keys add <name> | keys revoke <name>");
            return 2;
        }
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(FaasApplication.class)
                .web(WebApplicationType.NONE).bannerMode(Banner.Mode.OFF)
                .run("--faas.worker.enabled=false", "--logging.level.root=error")) {
            ApiKeys keys = context.getBean(ApiKeys.class);
            if (args[1].equals("add")) {
                System.out.println(keys.add(args[2]));
                System.err.println("This key is shown only once.");
            } else {
                System.out.println("Keys revoked: " + keys.revoke(args[2]));
            }
            return 0;
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            return 2;
        }
    }
}
