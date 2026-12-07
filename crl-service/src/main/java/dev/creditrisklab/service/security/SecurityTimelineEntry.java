package dev.creditrisklab.service.security;

import java.time.LocalDate;

public record SecurityTimelineEntry(String issuerId, String name, String rating, String sector,
                                    LocalDate validFrom, LocalDate validTo) {}
