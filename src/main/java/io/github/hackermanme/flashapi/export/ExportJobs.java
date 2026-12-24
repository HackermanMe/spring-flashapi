package io.github.hackermanme.flashapi.export;

import org.slf4j.MDC;
import java.util.Map;
import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.security.SecurityEvaluator;
import io.github.hackermanme.flashapi.tenant.OwnerContext;
import io.github.hackermanme.flashapi.tenant.ScopeContext;
import io.github.hackermanme.flashapi.tenant.Scopes;
import io.github.hackermanme.flashapi.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.i18n.SimpleTimeZoneAwareLocaleContext;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Background exports. Each job is two files in one directory: its state and the exported data.
 * Several instances can share the directory. While a job runs, its state file is touched
 * regularly: a file that has gone quiet belongs to an instance that stopped.
 */
public final class ExportJobs implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ExportJobs.class);
    private static final Duration HEARTBEAT = Duration.ofSeconds(15);
    private static final Duration QUIET = HEARTBEAT.multipliedBy(4);
    private static final String STATE = ".properties";

    @FunctionalInterface
    interface Work {
        /** Returns the number of rows written. */
        int writeTo(OutputStream out) throws IOException;
    }

    private final Path directory;
    private final int threshold;
    private final int maxPerUser;
    private final Duration retention;
    private final SecurityEvaluator securityEvaluator;
    private final ApplicationEventPublisher events;
    private final ExecutorService workers;
    private final ScheduledExecutorService timer;
    private final Set<String> active = ConcurrentHashMap.newKeySet();

    public ExportJobs(Path directory, int threshold, int maxPerUser, int threads, Duration retention,
                      SecurityEvaluator securityEvaluator, ApplicationEventPublisher events) {
        this.directory = directory.toAbsolutePath().normalize();
        this.threshold = threshold;
        this.maxPerUser = maxPerUser;
        this.retention = retention;
        this.securityEvaluator = securityEvaluator;
        this.events = events;
        createPrivateDirectory();
        ThreadFactory factory = Thread.ofPlatform().daemon().name("flashapi-export-", 0).factory();
        this.workers = Executors.newFixedThreadPool(Math.max(1, threads), factory);
        this.timer = Executors.newSingleThreadScheduledExecutor(factory);
        timer.scheduleWithFixedDelay(this::maintain, 0, HEARTBEAT.toSeconds(), TimeUnit.SECONDS);
    }

    boolean handles(long rows) {
        return rows > threshold;
    }

    /** Empty when this user already has too many jobs running. */
    synchronized Optional<ExportJob> submit(String owner, String name, ExportFormat format, String filename,
                                            Work work) throws IOException {
        String tenant = TenantContext.get();
        long running = list(owner, tenant).stream().filter(job -> job.status() == ExportJob.Status.RUNNING).count();
        if (running >= maxPerUser) return Optional.empty();

        ExportJob job = new ExportJob(UUID.randomUUID().toString(), owner, tenant, name, format, filename,
                ExportJob.Status.RUNNING, 0, null, Instant.now(), null);
        save(job);
        active.add(job.id());

        Scopes scopes = ScopeContext.get();
        OwnerContext.Reader reader = OwnerContext.get();
        var locale = new SimpleTimeZoneAwareLocaleContext(
                LocaleContextHolder.getLocale(), LocaleContextHolder.getTimeZone());
        Map<String, String> logContext = MDC.getCopyOfContextMap();
        workers.execute(securityEvaluator.asCurrentUser(() -> {
            if (logContext != null) MDC.setContextMap(logContext);
            TenantContext.set(tenant);
            ScopeContext.set(scopes);
            OwnerContext.set(reader);
            LocaleContextHolder.setLocaleContext(locale);
            try {
                run(job, work);
            } finally {
                LocaleContextHolder.resetLocaleContext();
                OwnerContext.clear();
                ScopeContext.clear();
                TenantContext.clear();
                MDC.clear();
            }
        }));
        return Optional.of(job);
    }

    private void run(ExportJob job, Work work) {
        Path part = directory.resolve(job.id() + ".part");
        ExportJob result;
        try {
            int rows;
            try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(part))) {
                rows = work.writeTo(out);
            }
            Files.move(part, dataFile(job));
            result = job.done(rows);
        } catch (Throwable e) {
            log.error("FlashAPI: background export {} of {} failed", job.id(), job.name(), e);
            delete(part);
            result = job.failed(ErrorCode.EXPORT_FAILED);
        }
        finish(result);
    }

    private void finish(ExportJob job) {
        try {
            save(job);
        } catch (IOException e) {
            log.error("FlashAPI: cannot record the end of export {}", job.id(), e);
        }
        active.remove(job.id());
        try {
            events.publishEvent(new ExportJobFinishedEvent(job));
        } catch (RuntimeException e) {
            log.error("FlashAPI: a listener failed on the end of export {}", job.id(), e);
        }
    }

    /** Most recent first. */
    public List<ExportJob> list(String owner, String tenant) {
        return all().stream()
                .filter(job -> belongsTo(job, owner, tenant))
                .sorted(Comparator.comparing(ExportJob::createdAt).reversed())
                .toList();
    }

    public Optional<ExportJob> find(String id, String owner, String tenant) {
        return load(id).filter(job -> belongsTo(job, owner, tenant));
    }

    /** The exported data of a finished job. */
    public Path dataFile(ExportJob job) {
        return directory.resolve(job.id() + "." + job.format().extension());
    }

    private static boolean belongsTo(ExportJob job, String owner, String tenant) {
        return job.owner().equals(owner) && Objects.equals(job.tenantId(), tenant);
    }

    private void maintain() {
        try {
            for (String id : active) {
                Path state = directory.resolve(id + STATE);
                if (Files.exists(state)) Files.setLastModifiedTime(state, FileTime.from(Instant.now()));
            }
            sweep();
        } catch (Exception e) {
            // an exception would cancel the timer, and every running job would look dead
            log.warn("FlashAPI: export maintenance failed, will retry", e);
        }
    }

    /** Deletes expired files and closes the jobs of instances that stopped. */
    void sweep() throws IOException {
        for (ExportJob job : all()) {
            Path state = directory.resolve(job.id() + STATE);
            if (job.status() != ExportJob.Status.RUNNING) {
                if (job.finishedAt().plus(retention).isBefore(Instant.now())) {
                    delete(dataFile(job));
                    delete(directory.resolve(job.id() + ".interrupted"));
                    delete(state);
                }
            } else if (!active.contains(job.id()) && isQuiet(state)) {
                try {
                    // several instances may notice: only the one that creates this file reports it
                    Files.createFile(directory.resolve(job.id() + ".interrupted"));
                } catch (FileAlreadyExistsException e) {
                    continue;
                }
                delete(directory.resolve(job.id() + ".part"));
                TenantContext.set(job.tenantId());
                try {
                    finish(job.failed(ErrorCode.EXPORT_INTERRUPTED));
                } finally {
                    TenantContext.clear();
                }
            }
        }
    }

    private static boolean isQuiet(Path state) throws IOException {
        try {
            return Files.getLastModifiedTime(state).toInstant().plus(QUIET).isBefore(Instant.now());
        } catch (NoSuchFileException e) {
            return false;
        }
    }

    private List<ExportJob> all() {
        try (Stream<Path> files = Files.list(directory)) {
            return files.map(file -> file.getFileName().toString())
                    .filter(name -> name.endsWith(STATE))
                    .map(name -> load(name.substring(0, name.length() - STATE.length())))
                    .flatMap(Optional::stream)
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private synchronized Optional<ExportJob> load(String id) {
        // ids come from URLs: nothing but a UUID may become a file name
        if (!id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) return Optional.empty();
        Properties state = new Properties();
        try (InputStream in = Files.newInputStream(directory.resolve(id + STATE))) {
            state.load(in);
        } catch (NoSuchFileException e) {
            return Optional.empty();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String finishedAt = state.getProperty("finishedAt");
        String error = state.getProperty("error");
        return Optional.of(new ExportJob(id, state.getProperty("owner"), state.getProperty("tenant"),
                state.getProperty("name"), ExportFormat.valueOf(state.getProperty("format")),
                state.getProperty("filename"), ExportJob.Status.valueOf(state.getProperty("status")),
                Integer.parseInt(state.getProperty("rows")), error == null ? null : ErrorCode.valueOf(error),
                Instant.parse(state.getProperty("createdAt")),
                finishedAt == null ? null : Instant.parse(finishedAt)));
    }

    private synchronized void save(ExportJob job) throws IOException {
        Properties state = new Properties();
        state.setProperty("owner", job.owner());
        if (job.tenantId() != null) state.setProperty("tenant", job.tenantId());
        state.setProperty("name", job.name());
        state.setProperty("format", job.format().name());
        state.setProperty("filename", job.filename());
        state.setProperty("status", job.status().name());
        state.setProperty("rows", String.valueOf(job.rows()));
        if (job.error() != null) state.setProperty("error", job.error().name());
        state.setProperty("createdAt", job.createdAt().toString());
        if (job.finishedAt() != null) state.setProperty("finishedAt", job.finishedAt().toString());

        // never let a reader see half a file
        Path draft = directory.resolve(job.id() + ".tmp");
        try (OutputStream out = Files.newOutputStream(draft)) {
            state.store(out, null);
        }
        Path target = directory.resolve(job.id() + STATE);
        try {
            Files.move(draft, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(draft, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void delete(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("FlashAPI: cannot delete {}", file, e);
        }
    }

    private void createPrivateDirectory() {
        try {
            if (Files.isDirectory(directory)) return;
            if (directory.getParent() != null) Files.createDirectories(directory.getParent());
            if (directory.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                Files.createDirectory(directory,
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            } else {
                Files.createDirectory(directory);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("FlashAPI: cannot create flashapi.export.background.directory", e);
        }
    }

    @Override
    public void close() {
        timer.shutdownNow();
        workers.shutdownNow();
        try {
            // lets interrupted jobs record their failure
            workers.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
