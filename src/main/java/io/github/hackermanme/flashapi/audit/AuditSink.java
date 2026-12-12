package io.github.hackermanme.flashapi.audit;

import java.util.List;

/**
 * Where audit entries are copied, besides the local table: a central audit service, a Kafka topic...
 * Declare one as a bean.
 *
 * <p>Entries stay in the table until this method returns. When it throws, the same batch is sent
 * again later, so an entry can arrive twice: its id tells them apart.
 */
@FunctionalInterface
public interface AuditSink {

    /** @param entries in the order they were written, never empty */
    void send(List<AuditEntry> entries) throws Exception;
}
