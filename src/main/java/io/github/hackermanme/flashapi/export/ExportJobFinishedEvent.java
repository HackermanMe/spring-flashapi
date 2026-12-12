package io.github.hackermanme.flashapi.export;

/** Published when a background export is ready or has failed: listen to it to notify its owner. */
public record ExportJobFinishedEvent(ExportJob job) {
}
