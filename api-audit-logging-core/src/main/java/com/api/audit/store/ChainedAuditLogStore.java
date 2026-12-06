package com.api.audit.store;

import com.api.audit.model.AuditChain;
import com.api.audit.model.AuditLogRecord;
import com.api.audit.spi.AuditLogSearchStore;
import com.api.audit.spi.AuditLogStore;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;

/**
 * Links every record into a hash chain before handing it to the configured store.
 *
 * <p><b>Why a store decorator and not the pipeline listener:</b> the chain must follow the order records
 * are <em>written</em>. The listener runs on an asynchronous executor, so two threads could take the same
 * tail and produce a chain that no reader can verify. Wrapping the store puts the sequencing and the write
 * in the same synchronized step, so chain order and storage order are the same thing by construction.
 *
 * <p><b>Seeding:</b> the tail is taken from the newest stored record when the store can be searched, so a
 * restart continues the existing chain instead of starting a second one. When the store cannot be searched
 * the chain restarts at {@link AuditChain#GENESIS}; the records are still individually verifiable and the
 * restart is visible as a link break, which is honest rather than silently wrong.
 *
 * <p>This decorator is opt-in: it is registered only when {@code audit.logging.hash-chain=true} (the
 * default) and it delegates everything except {@code save} and {@code saveAll}, so the search and
 * retention interfaces of the wrapped store stay available to the application.
 *
 * @author Puneet Swarup
 */
@Slf4j
public class ChainedAuditLogStore implements AuditLogStore {

  private final AuditLogStore delegate;
  private String tail;
  private boolean seeded;

  /**
   * Creates the decorator.
   *
   * @param delegate the store that actually persists the records
   */
  public ChainedAuditLogStore(AuditLogStore delegate) {
    this.delegate = delegate;
  }

  @Override
  public synchronized void save(AuditLogRecord record) {
    if (record == null) {
      return;
    }
    delegate.save(chain(record));
  }

  @Override
  public synchronized void saveAll(List<AuditLogRecord> records) {
    if (records == null || records.isEmpty()) {
      return;
    }
    List<AuditLogRecord> chained = new ArrayList<>(records.size());
    for (AuditLogRecord record : records) {
      chained.add(chain(record));
    }
    delegate.saveAll(chained);
  }

  /**
   * Reports the hash of the last record written through this decorator.
   *
   * @return the tail hash, or {@link AuditChain#GENESIS} before the first record
   */
  public synchronized String tail() {
    seedIfNeeded();
    return tail == null ? AuditChain.GENESIS : tail;
  }

  private AuditLogRecord chain(AuditLogRecord record) {
    seedIfNeeded();
    AuditLogRecord chained = AuditChain.chain(record, tail);
    tail = chained.getRecordHash();
    return chained;
  }

  private void seedIfNeeded() {
    if (seeded) {
      return;
    }
    seeded = true;
    tail = AuditChain.GENESIS;
    if (delegate instanceof AuditLogSearchStore searchStore) {
      try {
        var page =
            searchStore.search(
                com.api.audit.query.AuditLogQuery.builder()
                    .size(1)
                    .sortBy("timestamp")
                    .sortAscending(false)
                    .build());
        if (page != null && !page.getContent().isEmpty()) {
          String stored = page.getContent().get(0).getRecordHash();
          if (stored != null && !stored.isBlank()) {
            tail = stored;
            log.info("[AuditLog] hash chain resumed from the newest stored record");
          }
        }
      } catch (RuntimeException ex) {
        log.warn(
            "[AuditLog] could not read the newest record to resume the hash chain; starting a new one: {}",
            ex.getMessage());
      }
    }
  }
}
