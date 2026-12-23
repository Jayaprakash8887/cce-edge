package org.openphc.cce.edge.sygnal.notifier;

import java.util.UUID;
import org.openphc.cce.edge.config.EdgeProperties;
import org.openphc.cce.edge.sygnal.deviation.SygnalDeviation;
import org.openphc.cce.edge.sygnal.deviation.SygnalDeviationRepository;
import org.openphc.cce.edge.util.ExceptionMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The deviation notifier (C-14, sygnal-exchange.md section 2). Every {@code cce.edge.notifier.interval}
 * it runs pass 1, the new {@code deviation} rows ({@link NewDeviationRowHandler}), and then pass 2, the
 * closing of open deviations ({@link ClosingPass}). Each row is handled in its own transaction.
 */
@Component
public class DeviationNotifier implements SchedulingConfigurer {

    private static final Logger log = LoggerFactory.getLogger(DeviationNotifier.class);

    /** The most new rows one run handles (section 2.1). */
    static final int MAX_NEW_ROWS_PER_RUN = 100;

    /** How many rows a run handled in each pass. */
    public record Run(int newRows, int closed) {
    }

    private final NewDeviationRowHandler newRows;
    private final ClosingPass closing;
    private final SygnalDeviationRepository deviations;
    private final TransactionTemplate transaction;
    private final EdgeProperties.Notifier settings;

    public DeviationNotifier(NewDeviationRowHandler newRows, ClosingPass closing,
                             SygnalDeviationRepository deviations,
                             PlatformTransactionManager transactions, EdgeProperties props) {
        this.newRows = newRows;
        this.closing = closing;
        this.deviations = deviations;
        this.transaction = new TransactionTemplate(transactions);
        this.settings = props.notifier();
    }

    /** Runs every {@code cce.edge.notifier.interval}, the first time one interval after start. */
    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.addFixedDelayTask(new FixedDelayTask(this::run, settings.interval(), settings.interval()));
    }

    private void run() {
        try {
            notifyDue();
        } catch (RuntimeException e) {
            // The database is unavailable, for example. Nothing of the row was kept; the next run
            // claims it again.
            log.error("The deviation notifier stopped: {}", ExceptionMessages.rootMessage(e), e);
        }
    }

    /** Pass 1, then pass 2. */
    public Run notifyDue() {
        int handled = 0;
        while (handled < MAX_NEW_ROWS_PER_RUN && handleNext()) {
            handled++;
        }
        int closed = 0;
        for (UUID id : deviations.findIdsByReporterStatus(SygnalDeviation.ReporterStatus.OPEN)) {
            if (Boolean.TRUE.equals(transaction.execute(s -> closing.closeIfDone(id)))) {
                closed++;
            }
        }
        return new Run(handled, closed);
    }

    /** One new row, in its own transaction. A row the edge fails on is marked and logged, nothing sent. */
    private boolean handleNext() {
        try {
            return Boolean.TRUE.equals(transaction.execute(s -> newRows.handleNext()));
        } catch (NewDeviationRowHandler.RowFailed e) {
            log.error("{}; marked reported, nothing sent: {}", e.getMessage(),
                    ExceptionMessages.rootMessage(e.getCause()), e.getCause());
            transaction.executeWithoutResult(s -> newRows.markReported(e.rowId));
            return true;
        }
    }
}
