package com.dbbench;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class DbBenchApplication {

    public static void main(String[] args) {
        System.setProperty("net.spy.log.LoggerImpl", "net.spy.memcached.compat.log.SLF4JLogger");
        // Exit explicitly: driver event loops (e.g. Netty in Lettuce) must not keep the JVM alive.
        System.exit(SpringApplication.exit(SpringApplication.run(DbBenchApplication.class, args)));
    }
}
