package com.example.faas;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Forgets old jobs regularly. Runs in every process, so it does not depend on a worker being up. */
@Component
class Trimmer {

    private static final Logger log = LoggerFactory.getLogger(Trimmer.class);

    private final JobStore store;

    Trimmer(JobStore store) {
        this.store = store;
    }

    @Scheduled(fixedDelay = 5_000)
    void trim() {
        try {
            store.trim();
        } catch (DataAccessException e) {
            log.warn("Could not delete old jobs: {}", e.toString());
        }
    }
}
