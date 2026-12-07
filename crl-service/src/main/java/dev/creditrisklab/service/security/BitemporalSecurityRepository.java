package dev.creditrisklab.service.security;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class BitemporalSecurityRepository {
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public BitemporalSecurityRepository(JdbcClient jdbc, TransactionTemplate transaction, Clock clock) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.clock = clock;
    }

    public List<SecurityVersion> asOf(String securityId, LocalDate validAt, Instant knownAt) {
        return jdbc.sql("""
                SELECT security_id, issuer_id, name, rating, sector, valid_from, valid_to,
                       recorded_from, recorded_to
                FROM security
                WHERE security_id = :id
                  AND valid_from <= :validAt AND :validAt < valid_to
                  AND recorded_from <= :knownAt AND :knownAt < recorded_to
                """)
                .param("id", securityId).param("validAt", validAt)
                .param("knownAt", Timestamp.from(knownAt))
                .query((rs, row) -> new SecurityVersion(rs.getString("security_id"), rs.getString("issuer_id"),
                        rs.getString("name"), rs.getString("rating"), rs.getString("sector"),
                        rs.getObject("valid_from", LocalDate.class), readValidTo(rs.getString("valid_to")),
                        rs.getTimestamp("recorded_from").toInstant(), readRecordedTo(rs.getString("recorded_to"), rs.getTimestamp("recorded_to")))).list();
    }

    /** Closes current system-time versions and inserts a complete replacement timeline atomically. */
    public void replaceTimeline(String securityId, List<SecurityTimelineEntry> correctedTimeline) {
        if (correctedTimeline == null || correctedTimeline.isEmpty()) {
            throw new IllegalArgumentException("corrected timeline must contain at least one row");
        }
        Instant recordedAt = clock.instant();
        transaction.executeWithoutResult(status -> {
            jdbc.sql("UPDATE security SET recorded_to = :at WHERE security_id = :id AND recorded_to = 'infinity'::timestamptz")
                    .param("at", Timestamp.from(recordedAt)).param("id", securityId).update();
            for (SecurityTimelineEntry entry : correctedTimeline) {
                jdbc.sql("""
                        INSERT INTO security (security_id, issuer_id, name, rating, sector,
                                              valid_from, valid_to, recorded_from, recorded_to)
                        VALUES (:id, :issuer, :name, :rating, :sector, :validFrom,
                                COALESCE(CAST(:validTo AS date), 'infinity'::date), :recordedFrom, 'infinity')
                        """)
                        .param("id", securityId).param("issuer", entry.issuerId()).param("name", entry.name())
                        .param("rating", entry.rating()).param("sector", entry.sector())
                        .param("validFrom", entry.validFrom()).param("validTo", entry.validTo())
                        .param("recordedFrom", Timestamp.from(recordedAt)).update();
            }
        });
    }

    private static LocalDate readValidTo(String value) { return "infinity".equals(value) ? LocalDate.MAX : LocalDate.parse(value); }
    private static Instant readRecordedTo(String value, Timestamp timestamp) {
        return "infinity".equals(value) ? Instant.MAX : timestamp.toInstant();
    }
}
