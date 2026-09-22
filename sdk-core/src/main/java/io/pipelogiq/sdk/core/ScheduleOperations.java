package io.pipelogiq.sdk.core;

import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.core.client.*;
import java.util.concurrent.CompletableFuture;

/**
 * Schedule management. Archived schedules are retained by the server; there is no destructive
 * delete.
 */
public final class ScheduleOperations {
  private final PipelogiqClient client;

  ScheduleOperations(PipelogiqClient client) {
    this.client = client;
  }

  public ScheduleDraft define(String name) {
    return client.schedule(name);
  }

  public ScheduleResponse get(String name) {
    return PipelogiqApiClient.await(getAsync(name));
  }

  public CompletableFuture<ScheduleResponse> getAsync(String name) {
    return client.execute(() -> client.api().getScheduleAsync(name), ScheduleResponse::new);
  }

  public SchedulePage list() {
    return list(null, null, null);
  }

  public SchedulePage list(ScheduleStatus status) {
    return list(status, null, null);
  }

  public SchedulePage list(ScheduleStatus status, String cursor, Integer limit) {
    return PipelogiqApiClient.await(listAsync(status, cursor, limit));
  }

  public CompletableFuture<SchedulePage> listAsync() {
    return listAsync(null, null, null);
  }

  public CompletableFuture<SchedulePage> listAsync(ScheduleStatus status) {
    return listAsync(status, null, null);
  }

  public CompletableFuture<SchedulePage> listAsync(
      ScheduleStatus status, String cursor, Integer limit) {
    if (status == ScheduleStatus.UNKNOWN)
      throw new IllegalArgumentException("Cannot filter by an unknown schedule status");
    return client.execute(
        () ->
            client
                .api()
                .listSchedulesAsync(status == null ? null : status.wireValue(), cursor, limit),
        SchedulePage::new);
  }

  public ScheduleRunPage history(String name) {
    return history(name, null, null);
  }

  public ScheduleRunPage history(String name, String cursor, Integer limit) {
    return PipelogiqApiClient.await(historyAsync(name, cursor, limit));
  }

  public CompletableFuture<ScheduleRunPage> historyAsync(String name) {
    return historyAsync(name, null, null);
  }

  public CompletableFuture<ScheduleRunPage> historyAsync(
      String name, String cursor, Integer limit) {
    return client.execute(
        () -> client.api().scheduleRunsAsync(name, cursor, limit), ScheduleRunPage::new);
  }

  public ScheduleResponse pause(String name) {
    return PipelogiqApiClient.await(pauseAsync(name));
  }

  public CompletableFuture<ScheduleResponse> pauseAsync(String name) {
    return client.execute(() -> client.api().pauseScheduleAsync(name), ScheduleResponse::new);
  }

  public ScheduleResponse resume(String name) {
    return PipelogiqApiClient.await(resumeAsync(name));
  }

  public CompletableFuture<ScheduleResponse> resumeAsync(String name) {
    return client.execute(() -> client.api().resumeScheduleAsync(name), ScheduleResponse::new);
  }

  public ScheduleResponse archive(String name) {
    return PipelogiqApiClient.await(archiveAsync(name));
  }

  public CompletableFuture<ScheduleResponse> archiveAsync(String name) {
    return client.execute(() -> client.api().archiveScheduleAsync(name), ScheduleResponse::new);
  }

  public ScheduleTriggerResponse trigger(String name) {
    return trigger(name, null);
  }

  public ScheduleTriggerResponse trigger(String name, Object firstStageInput) {
    return PipelogiqApiClient.await(triggerAsync(name, firstStageInput));
  }

  public CompletableFuture<ScheduleTriggerResponse> triggerAsync(String name) {
    return triggerAsync(name, null);
  }

  public CompletableFuture<ScheduleTriggerResponse> triggerAsync(
      String name, Object firstStageInput) {
    return client.execute(
        () -> client.api().triggerScheduleAsync(name, firstStageInput),
        ScheduleTriggerResponse::new);
  }
}
