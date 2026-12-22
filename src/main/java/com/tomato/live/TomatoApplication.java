package com.tomato.live;

import com.tomato.live.common.DatabaseUrl;
import com.tomato.live.common.TomatoProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(TomatoProperties.class)
public class TomatoApplication {
    public static void main(String[] args) {
        DatabaseUrl.adaptFromEnvironment();
        SpringApplication.run(TomatoApplication.class, args);
    }
}
