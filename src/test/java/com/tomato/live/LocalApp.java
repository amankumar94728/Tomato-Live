package com.tomato.live;

import org.springframework.boot.SpringApplication;

/** Runs the whole system on this machine without Docker. Data is thrown away on exit. */
public class LocalApp {
    public static void main(String[] args) {
        Infrastructure.start().forEach(System::setProperty);
        SpringApplication.run(TomatoApplication.class, args);
        String port = System.getenv().getOrDefault("PORT", "8080");
        System.out.printf("%n  Tomato Live is running%n  Console  http://localhost:%s%n  API docs http://localhost:%s/docs%n  Admin    admin@tomato.local / admin-password%n%n", port, port);
    }
}
