package io.github.hackermanme.flashapi.export;

import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.security.SecurityEvaluator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class ExportJobsTest {

    @TempDir Path directory;

    private final List<Object> events = new CopyOnWriteArrayList<>();

    private ExportJobs jobs(Duration retention) {
        return new ExportJobs(directory, 0, 3, 1, retention, new SecurityEvaluator(), events::add);
    }

    private ExportJob submit(ExportJobs jobs, ExportJobs.Work work) throws IOException {
        return jobs.submit("alice", "Product", ExportFormat.CSV, "products.csv", work).orElseThrow();
    }

    @Test
    void aJobLeftByAStoppedInstanceIsReportedOnce() throws Exception {
        CountDownLatch never = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        try (ExportJobs stopped = jobs(Duration.ofHours(1)); ExportJobs next = jobs(Duration.ofHours(1))) {
            ExportJob job = submit(stopped, out -> {
                started.countDown();
                try {
                    never.await(20, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                return 0;
            });
            started.await(5, TimeUnit.SECONDS);

            next.sweep();
            assertThat(next.find(job.id(), "alice", null).orElseThrow().status())
                    .as("still alive elsewhere").isEqualTo(ExportJob.Status.RUNNING);

            Files.setLastModifiedTime(directory.resolve(job.id() + ".properties"),
                    FileTime.from(Instant.now().minusSeconds(120)));
            next.sweep();
            next.sweep();

            ExportJob failed = next.find(job.id(), "alice", null).orElseThrow();
            assertThat(failed.status()).isEqualTo(ExportJob.Status.FAILED);
            assertThat(failed.error()).isEqualTo(ErrorCode.EXPORT_INTERRUPTED);
            assertThat(events).hasSize(1);
            assertThat(directory.resolve(job.id() + ".part")).doesNotExist();
        }
    }

    @Test
    void expiredFilesAreDeleted() throws Exception {
        try (ExportJobs jobs = jobs(Duration.ZERO)) {
            submit(jobs, out -> {
                out.write(1);
                return 1;
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (events.isEmpty() && System.nanoTime() < deadline) Thread.onSpinWait();
            Thread.sleep(5);

            jobs.sweep();
            assertThat(directory).isEmptyDirectory();
        }
    }

    @Test
    void onlyAnIdCanNameAFile() throws Exception {
        Files.writeString(directory.resolve("secret.properties"), "owner=alice");
        try (ExportJobs jobs = jobs(Duration.ofHours(1))) {
            assertThat(jobs.find("secret", "alice", null)).isEmpty();
            assertThat(jobs.find("../secret", "alice", null)).isEmpty();
            assertThat(jobs.list("alice", null)).isEmpty();
        }
    }
}
