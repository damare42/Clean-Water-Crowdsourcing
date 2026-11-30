package server.support;

import model.BoundingBox;
import model.WaterSourceReport;
import model.WaterSourceReportDraft;
import model.persistence.InMemoryReportRepository;
import server.persistence.ServerAccountRepository;
import server.persistence.ServerReportRepository;
import server.persistence.StoredSourceReport;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The core's in-memory source report repository plus reporter ids, boxes and paging, for
 * hermetic tests. Thread-safe.
 */
public final class InMemoryServerReportRepository implements ServerReportRepository {

    private final ServerAccountRepository accounts;
    private InMemoryReportRepository delegate = new InMemoryReportRepository();
    private final Map<Integer, UUID> reporters = new HashMap<>();

    public InMemoryServerReportRepository(ServerAccountRepository accounts) {
        this.accounts = accounts;
    }

    public synchronized void clear() {
        delegate = new InMemoryReportRepository();
        reporters.clear();
    }

    @Override
    public synchronized WaterSourceReport add(WaterSourceReportDraft draft) {
        WaterSourceReport report = delegate.add(draft);
        accounts.findUuid(draft.reporter()).ifPresent(id -> reporters.put(report.getReportNumber(), id));
        return report;
    }

    @Override
    public synchronized List<WaterSourceReport> findAll() {
        return delegate.findAll();
    }

    @Override
    public synchronized Optional<WaterSourceReport> findByNumber(int reportNumber) {
        return delegate.findByNumber(reportNumber);
    }

    @Override
    public synchronized int nextReportNumber() {
        return delegate.nextReportNumber();
    }

    @Override
    public synchronized List<StoredSourceReport> page(BoundingBox box, int after, int limit) {
        return delegate.findAll().stream()
                .filter(r -> r.getReportNumber() > after && box.contains(r.getLocation()))
                .limit(limit)
                .map(this::stored)
                .toList();
    }

    @Override
    public synchronized Optional<StoredSourceReport> find(int number) {
        return delegate.findByNumber(number).map(this::stored);
    }

    private StoredSourceReport stored(WaterSourceReport report) {
        return new StoredSourceReport(report, reporters.get(report.getReportNumber()));
    }
}
