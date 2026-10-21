package com.incidentradar.demo.commandes;

import com.incidentradar.demo.support.Chaos;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Demo shop: orders service. Calls the catalogue, so a catalogue failure also shows up here. */
@SpringBootApplication
@EnableScheduling
@Import(Chaos.class)
public class CommandesApplication {

    public static void main(String[] args) {
        SpringApplication.run(CommandesApplication.class, args);
    }
}
