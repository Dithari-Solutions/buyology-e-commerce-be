package com.buyology.ecommerce.distributor.common;

import com.buyology.ecommerce.common.utils.BusinessZone;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * Human document numbers: {@code DO-261129-0042} for an order, {@code INV-}, {@code BT-}, {@code APR-},
 * {@code RCPT-} for the rest. The date is the Dubai business day; the counter is one Postgres sequence
 * shared by every kind, so a number is never handed out twice, by either server.
 */
@Component
public class DocumentNumbers {

    public static final String ORDER = "DO";
    public static final String INVOICE = "INV";
    public static final String BANK_TRANSFER = "BT";
    public static final String APPROVAL = "APR";
    public static final String RECEIPT = "RCPT";

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyMMdd");

    private final JdbcTemplate jdbc;
    private final Clock clock;

    @Autowired
    public DocumentNumbers(JdbcTemplate jdbc) {
        this(jdbc, Clock.system(BusinessZone.ID));
    }

    DocumentNumbers(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public String next(String prefix) {
        Long value = jdbc.queryForObject("SELECT nextval('distributor_document_seq')", Long.class);
        return format(prefix, LocalDate.now(clock.withZone(BusinessZone.ID)), value == null ? 0 : value);
    }

    static String format(String prefix, LocalDate day, long counter) {
        return prefix + "-" + DAY.format(day) + "-" + String.format("%04d", counter);
    }
}
