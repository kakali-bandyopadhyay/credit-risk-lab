package dev.creditrisklab.service.security;

import java.time.LocalDate;
import java.time.Instant;

public record SecurityVersion(String securityId, String issuerId, String name, String rating,
                              String sector, LocalDate validFrom, LocalDate validTo,
                              Instant recordedFrom, Instant recordedTo) {}
